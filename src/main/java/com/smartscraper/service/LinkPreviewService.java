package com.smartscraper.service;

import com.smartscraper.util.RobotsTxtChecker;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Reads the opening text and preview image of a web page, for search result cards
 * and the PDF export. Respects robots.txt and only talks to public addresses.
 */
@Service
public class LinkPreviewService {

    private static final Logger logger = LoggerFactory.getLogger(LinkPreviewService.class);
    private static final String USER_AGENT = "SmartScraper/1.0 (Educational Research Tool)";
    private static final int TIMEOUT_MS = 12000;
    private static final int MAX_PAGE_BYTES = 2_000_000;
    private static final int MAX_IMAGE_BYTES = 4_000_000;

    // Browser, cookie and script warnings that pages put ahead of their real text.
    private static final Pattern NOTICE = Pattern.compile(
            "thank you for visiting|browser version|up to date browser|enable javascript|javascript is (disabled|required)"
                    + "|(uses?|accept) cookies|cookie (policy|settings)",
            Pattern.CASE_INSENSITIVE);

    /** {@code image} is an absolute address, or empty when the page names none. */
    public record Preview(List<String> paragraphs, String image) {
    }

    private final RobotsTxtChecker robots = new RobotsTxtChecker();
    private final Map<String, Preview> cache = new ConcurrentHashMap<>();

    public Preview preview(String url) {
        Preview cached = cache.get(url);
        if (cached != null) {
            return cached;
        }
        Preview preview = new Preview(List.of(), "");
        try {
            if (robots.isAllowed(url)) {
                Connection.Response reply = get(url, "text/html", MAX_PAGE_BYTES);
                if (reply != null && String.valueOf(reply.contentType()).contains("html")) {
                    preview = read(reply.parse());
                }
            }
        } catch (Exception e) {
            // Not remembered: a slow or unreachable page gets another try next time.
            logger.info("No preview for {}: {}", url, e.getMessage());
            return preview;
        }
        if (cache.size() > 500) {
            cache.clear();
        }
        cache.put(url, preview);
        return preview;
    }

    /** The page's own one-line description, which suits shop pages better than their body text. */
    public Preview description(String url) {
        Preview cached = cache.get("about:" + url);
        if (cached != null) {
            return cached;
        }
        List<String> text = List.of();
        try {
            if (robots.isAllowed(url)) {
                Connection.Response reply = get(url, "text/html", MAX_PAGE_BYTES);
                if (reply != null && String.valueOf(reply.contentType()).contains("html")) {
                    String about = meta(reply.parse(), "meta[property=og:description], meta[name=description]");
                    text = about.isEmpty() ? List.of() : List.of(shorten(about, 400));
                }
            }
        } catch (Exception e) {
            logger.info("No description for {}: {}", url, e.getMessage());
            return new Preview(text, "");
        }
        Preview preview = new Preview(text, "");
        cache.put("about:" + url, preview);
        return preview;
    }

    /** The image's bytes in a format a PDF can hold, or null. */
    public byte[] image(String url) {
        if (url.isEmpty()) {
            return null;
        }
        try {
            // Asking for JPEG or PNG gets many image servers to avoid WebP.
            Connection.Response reply = get(url, "image/jpeg,image/png,image/gif", MAX_IMAGE_BYTES);
            return reply == null ? null : reply.bodyAsBytes();
        } catch (Exception e) {
            logger.debug("No image from {}: {}", url, e.getMessage());
            return null;
        }
    }

    private static Preview read(Document page) {
        List<String> paragraphs = new ArrayList<>();
        for (Element p : page.select("article p, main p, p")) {
            String text = p.text().trim();
            boolean chrome = p.parents().stream().anyMatch(a -> a.normalName().matches("nav|header|footer|aside|form"));
            if (!chrome && text.length() >= 80 && !NOTICE.matcher(text).find() && paragraphs.stream().noneMatch(seen -> seen.startsWith(text.substring(0, 40)))) {
                paragraphs.add(shorten(text, 380));
                if (paragraphs.size() == 2) {
                    break;
                }
            }
        }
        if (paragraphs.isEmpty()) {
            String description = meta(page, "meta[property=og:description], meta[name=description]");
            if (!description.isEmpty()) {
                paragraphs.add(shorten(description, 500));
            }
        }
        Element image = page.selectFirst("meta[property=og:image], meta[name=twitter:image]");
        String address = image == null ? "" : image.absUrl("content");
        return new Preview(paragraphs, address.startsWith("http") ? address : "");
    }

    private static String meta(Document page, String selector) {
        Element found = page.selectFirst(selector);
        return found == null ? "" : found.attr("content").trim();
    }

    /** Follows redirects by hand so that every hop is checked to be a public web address. */
    private Connection.Response get(String url, String accept, int maxBytes) throws IOException {
        String next = url;
        for (int hop = 0; hop < 5; hop++) {
            URI uri = URI.create(next.replace(" ", "%20"));
            requirePublic(uri);
            Connection.Response reply = Jsoup.connect(uri.toString())
                    .userAgent(USER_AGENT)
                    .header("Accept", accept)
                    .timeout(TIMEOUT_MS)
                    .maxBodySize(maxBytes)
                    .followRedirects(false)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(true)
                    .execute();
            int status = reply.statusCode();
            String location = reply.header("Location");
            if (status >= 300 && status < 400 && location != null) {
                next = uri.resolve(location.replace(" ", "%20")).toString();
                continue;
            }
            return status == 200 ? reply : null;
        }
        return null;
    }

    private static void requirePublic(URI uri) throws IOException {
        if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
            throw new IOException("Not a web address: " + uri);
        }
        for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
            byte first = address.getAddress()[0];
            boolean uniqueLocal = address.getAddress().length == 16 && (first & 0xfe) == 0xfc;
            if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress() || address.isMulticastAddress() || uniqueLocal) {
                throw new IOException("Refusing a private address: " + uri.getHost());
            }
        }
    }

    private static String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int space = text.lastIndexOf(' ', max);
        return text.substring(0, space > 0 ? space : max) + "…";
    }
}
