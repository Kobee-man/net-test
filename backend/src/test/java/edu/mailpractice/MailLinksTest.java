package edu.mailpractice;

import org.junit.jupiter.api.Test;
import org.jsoup.Jsoup;
import static org.assertj.core.api.Assertions.*;

class MailLinksTest {
    @Test void acceptsOnlyExplicitHttpHttpsAndSingleMailtoWithoutCredentialsOrHeaders() {
        for (String url:new String[]{"https://example.com/a?q=1&x=2#part","http://example.org","mailto:student@example.com"})
            assertThat(MailLinks.safeUrl(url)).isEqualTo(url);
        for (String url:new String[]{"javascript:alert(1)","data:text/html,test","file:///C:/secret","//example.com","https://name:secret@example.com",
            "https://example.com\nnext","mailto:a@example.com?body=attack","mailto:a@example.com%0aBcc:evil@example.com","https://example.com\\@evil.com","https://"})
            assertThat(MailLinks.safeUrl(url)).isNull();
    }
    @Test void rendersNamedAndBareLinksButEscapesAllMarkupAndLeavesUnsafeLinksAsText() {
        String body="<img src=x onerror=alert(1)>\n[项目主页](https://example.org/p?a=1&b=2)\n访问 https://example.net/path。\nmailto:friend@example.com\n[危险](javascript:alert(1))";
        String html=MailLinks.html(body); var doc=Jsoup.parse(html);
        assertThat(doc.select("a")).hasSize(3); assertThat(doc.select("img,script,iframe")).isEmpty();
        assertThat(doc.select("a").get(0).attr("href")).isEqualTo("https://example.org/p?a=1&b=2");
        assertThat(doc.select("a").get(0).text()).isEqualTo("项目主页");
        assertThat(doc.select("a").get(1).attr("href")).isEqualTo("https://example.net/path");
        assertThat(html).contains("&lt;img", "a=1&amp;b=2", "noopener noreferrer");
        assertThat(doc.text()).contains("[危险](javascript:alert(1))");
    }
    @Test void convertsHtmlOnlyLinksToPlainRepresentationWithoutLoadingRemoteAssetsOrActiveContent() {
        String html="<p>中文 &amp; 文本<a href='https://example.com/path?a=1&amp;b=2'>查看文档</a></p><p>下一段</p>"
            +"<a href='javascript:alert(1)'>危险链接</a><script>secret-script()</script><style>secret-style</style><img src='https://tracking.invalid/pixel'>"
            +"<iframe>secret-frame</iframe><a href='mailto:friend@example.org'>联系同学</a>";
        String plain=MailLinks.plainFromHtml(html);
        assertThat(plain).contains("中文 & 文本[查看文档](https://example.com/path?a=1&b=2)","\n下一段","危险链接","[联系同学](mailto:friend@example.org)");
        assertThat(plain).doesNotContain("javascript:","secret-script","secret-style","secret-frame","tracking.invalid","<p>");
        assertThat(Jsoup.parse(MailLinks.html(plain)).select("a")).hasSize(2);
    }
}
