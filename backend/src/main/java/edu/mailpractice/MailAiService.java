package edu.mailpractice;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.mailpractice.Domain.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Orchestrates the two extension features:
 *
 * <ul>
 *   <li><b>垃圾/钓鱼甄别</b> — instant local rule baseline, optional DeepSeek agent analysis, cached per
 *       user and message so list badges stay consistent without re-running anything.</li>
 *   <li><b>快速关键词提取</b> — part of every baseline, so keywords appear immediately on open and never
 *       depend on a paid API call.</li>
 * </ul>
 *
 * <p>Ownership is enforced through the caller's mailbox entry, never through a caller-supplied message id.
 * The stored analysis contains only the verdict and extracted terms, never the mail body or any key material.
 */
@Service
public class MailAiService {
    private final Repositories.Entries entries;
    private final Repositories.Messages messages;
    private final Repositories.Attachments attachments;
    private final Repositories.AiAnalyses analyses;
    private final MailAiAgent agent;
    private final ObjectMapper json;
    private final String localDomain;
    private final int agentCallsPerHour;
    private final Map<Long, ArrayDeque<Long>> agentCalls = new ConcurrentHashMap<>();

    public MailAiService(Repositories.Entries entries, Repositories.Messages messages,
                         Repositories.Attachments attachments, Repositories.AiAnalyses analyses,
                         MailAiAgent agent, ObjectMapper json,
                         @Value("${mail-system.domain:campus.test}") String localDomain,
                         @Value("${mail-system.ai.max-agent-calls-per-hour:40}") int agentCallsPerHour) {
        this.entries = entries; this.messages = messages; this.attachments = attachments;
        this.analyses = analyses; this.agent = agent; this.json = json;
        this.localDomain = localDomain; this.agentCallsPerHour = Math.max(1, agentCallsPerHour);
    }

    /** Cached analysis for one message, or {@code null} when it has never been analysed. */
    public Map<String, Object> view(Long accountId, Long entryId) {
        MailboxEntry entry = own(accountId, entryId);
        AiAnalysis cached = analyses.findByAccountIdAndMessageId(accountId, entry.messageId).orElse(null);
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("analysis", cached == null ? null : view(cached));
        result.put("aiConfigured", agent.configured());
        result.put("model", agent.model());
        result.put("agentRemaining", remaining(accountId));
        return result;
    }

    /** Runs the offline baseline ({@code rules}) or the DeepSeek agent ({@code agent}) and caches it. */
    public Map<String, Object> analyze(Long accountId, Long entryId, String mode) {
        MailboxEntry entry = own(accountId, entryId);
        MailMessage message = messages.findById(entry.messageId).orElseThrow(ApiError::missing);
        List<Attachment> files = attachments.findByMessageId(message.id);
        AiRules.Assessment baseline = AiRules.assess(message, files, localDomain);

        MailAiAgent.Result result;
        if ("agent".equals(mode)) {
            if (!agent.configured()) {
                result = new MailAiAgent.Result(baseline.riskLevel(), baseline.riskScore(), baseline.category(),
                    baseline.summary(), baseline.reasons(), baseline.keywords(), "RULES", "",
                    "未配置 DEEPSEEK_API_KEY，本次使用本地规则引擎", List.of());
            } else {
                consumeAgentQuota(accountId);
                result = agent.analyze(message, files, baseline);
            }
        } else {
            result = new MailAiAgent.Result(baseline.riskLevel(), baseline.riskScore(), baseline.category(),
                baseline.summary(), baseline.reasons(), baseline.keywords(), "RULES", "", null, List.of());
        }

        persist(accountId, message.id, result);
        Map<String, Object> view = view(accountId, entryId);
        view.put("trace", result.trace());
        return view;
    }

    private void persist(Long accountId, String messageId, MailAiAgent.Result result) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                save(accountId, messageId, result);
                return;
            } catch (DataIntegrityViolationException concurrentInsert) {
                // Another request inserted the same (account, message) row first; update it instead.
                if (attempt == 1) throw concurrentInsert;
            }
        }
    }

    private void save(Long accountId, String messageId, MailAiAgent.Result result) {
        AiAnalysis row = analyses.findByAccountIdAndMessageId(accountId, messageId).orElseGet(AiAnalysis::new);
        row.accountId = accountId;
        row.messageId = messageId;
        row.riskLevel = result.riskLevel();
        row.riskScore = result.riskScore();
        row.category = result.category();
        row.summary = result.summary();
        row.reasonsJson = write(result.reasons());
        row.keywordsJson = write(result.keywords());
        row.engine = result.engine();
        row.model = result.model();
        row.note = result.note();
        row.updatedAt = Instant.now();
        if (row.createdAt == null) row.createdAt = row.updatedAt;
        analyses.save(row);
    }

    private Map<String, Object> view(AiAnalysis analysis) {
        LinkedHashMap<String, Object> value = new LinkedHashMap<>();
        value.put("messageId", analysis.messageId);
        value.put("riskLevel", analysis.riskLevel);
        value.put("riskScore", analysis.riskScore);
        value.put("category", analysis.category);
        value.put("summary", analysis.summary);
        value.put("reasons", read(analysis.reasonsJson, new TypeReference<List<String>>() {}, List.of()));
        value.put("keywords", read(analysis.keywordsJson,
            new TypeReference<List<AiRules.Keyword>>() {}, List.of()));
        value.put("engine", analysis.engine);
        value.put("model", analysis.model);
        value.put("note", analysis.note);
        value.put("createdAt", analysis.createdAt);
        value.put("updatedAt", analysis.updatedAt);
        return value;
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception failure) { return "[]"; }
    }

    private <T> T read(String value, TypeReference<T> type, T fallback) {
        if (value == null || value.isBlank()) return fallback;
        try { return json.readValue(value, type); }
        catch (Exception failure) { return fallback; }
    }

    private MailboxEntry own(Long accountId, Long entryId) {
        return entries.findById(entryId).filter(entry -> entry.accountId.equals(accountId))
            .orElseThrow(ApiError::missing);
    }

    /** Simple per-account hourly budget so a demo cannot accidentally run the agent in a loop. */
    private synchronized void consumeAgentQuota(Long accountId) {
        long now = System.currentTimeMillis();
        ArrayDeque<Long> calls = agentCalls.computeIfAbsent(accountId, ignored -> new ArrayDeque<>());
        while (!calls.isEmpty() && calls.getFirst() < now - 3_600_000L) calls.removeFirst();
        if (calls.size() >= agentCallsPerHour)
            throw new ApiError(429, "AI 深度研判次数已达每小时上限，请稍后再试或先使用本地规则结果");
        calls.addLast(now);
    }

    private synchronized int remaining(Long accountId) {
        ArrayDeque<Long> calls = agentCalls.get(accountId);
        if (calls == null) return agentCallsPerHour;
        long now = System.currentTimeMillis();
        while (!calls.isEmpty() && calls.getFirst() < now - 3_600_000L) calls.removeFirst();
        return Math.max(0, agentCallsPerHour - calls.size());
    }
}
