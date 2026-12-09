package edu.mailpractice;

import org.jsoup.Jsoup;
import org.jsoup.nodes.TextNode;
import java.net.URI;
import java.util.regex.Pattern;

/** Store readable plain text; generate only escaped, allowlisted links for outgoing HTML. */
final class MailLinks {
    private MailLinks() {}
    private static final Pattern LINKS=Pattern.compile(
        "\\[([^\\[\\]\\r\\n]{1,200})\\]\\(([^\\s<>\\[\\]]{1,2048})\\)|(?<![\\p{L}\\p{N}_:/@])(?:https?://|mailto:)[^\\s<>\\\"'\\[\\]（）。，；！？、]+",
        Pattern.CASE_INSENSITIVE);
    static String safeUrl(String value) {
        try {
            if (value==null || value.length()>2048 || value.matches(".*[\\s\\p{Cntrl}<>\\\"'\\\\].*")) return null;
            URI uri=new URI(value);
            String scheme=uri.getScheme()==null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (scheme.equals("http") || scheme.equals("https")) {
                if (uri.getHost()==null || uri.getHost().isBlank() || uri.getRawUserInfo()!=null) return null;
            } else if (scheme.equals("mailto")) {
                // A single address only: no mail headers/body or encoded CR/LF supplied by a message.
                if (!value.substring(7).matches("[A-Za-z0-9.!#$&*+/=_`{|}~^-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,63}")) return null;
            } else return null;
            return value;
        } catch (Exception invalid) { return null; }
    }
    private static String escape(String value) {
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
    static String html(String body) {
        var matcher=LINKS.matcher(body); var result=new StringBuilder("<!doctype html><html><head><meta charset=\"UTF-8\"></head><body><div style=\"white-space:pre-wrap;overflow-wrap:anywhere\">");
        int cursor=0;
        while (matcher.find()) {
            result.append(escape(body.substring(cursor,matcher.start())));
            String label=matcher.group(1),url=matcher.group(2);
            if (url==null) {
                url=matcher.group();
                // Leave surrounding prose punctuation outside bare URLs.
                while (!url.isEmpty() && ".,;:!?)}".indexOf(url.charAt(url.length()-1))>=0) url=url.substring(0,url.length()-1);
            }
            String safe=safeUrl(url);
            if (safe==null) result.append(escape(matcher.group()));
            else {
                result.append("<a href=\"").append(escape(safe)).append("\" target=\"_blank\" rel=\"noopener noreferrer\">")
                    .append(escape(label==null ? url : label)).append("</a>");
                if (label==null) result.append(escape(matcher.group().substring(url.length())));
            }
            cursor=matcher.end();
        }
        return result.append(escape(body.substring(cursor))).append("</div></body></html>").toString();
    }
    static String plainFromHtml(String html) {
        var doc=Jsoup.parse(html);
        doc.select("script,style,iframe,object,embed,svg,math,template,form").remove();
        for (var anchor:doc.select("a[href]")) {
            String label=anchor.text().replace('[','(').replace(']',')').replaceAll("[\\r\\n]+"," ");
            String url=safeUrl(anchor.attr("href").strip());
            String display=label;
            if (url!=null) {
                url=url.replace("(","%28").replace(")","%29");
                display=label.isBlank() || label.equals(url) ? url : label.length()<=200 ? "["+label+"]("+url+")" : label+" "+url;
            }
            anchor.replaceWith(new TextNode(display));
        }
        for (var block:doc.select("p,div,li,h1,h2,h3,h4,h5,h6,tr,blockquote,pre")) block.appendChild(new TextNode("\n"));
        // No HTML is stored for browser rendering, and no remote image is fetched.
        return doc.body().wholeText();
    }
}
