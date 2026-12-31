package com.smartscraper.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartscraper.exception.ScrapingException;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Scholarly paper search using the open OpenAlex API, with Crossref as a
 * fallback. Google Scholar forbids automated access, so it is not used.
 */
@Service
public class ScholarService {

    private static final Logger logger = LoggerFactory.getLogger(ScholarService.class);
    private static final String USER_AGENT = "SmartScraper/1.0 (Educational Research Tool)";
    private static final int PAGE_SIZE = 10;
    private static final Duration CACHE_TIME = Duration.ofMinutes(30);

    public record Paper(String title, String url, List<String> authors, String venue, Integer year,
                        String summary, Integer citedBy, String pdfUrl, String openAlexId) {
    }

    public record Page(List<Paper> papers, long total, String source, Instant fetched) {
    }

    private final String openAlexKey;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, Page> cache = new ConcurrentHashMap<>();

    public ScholarService(@Value("${OPENALEX_API_KEY:}") String openAlexKey) {
        this.openAlexKey = openAlexKey.trim();
    }

    /**
     * @param topic  words to search for; ignored when {@code cites} is given
     * @param since  earliest publication year, or null for any time
     * @param byDate newest first instead of most relevant
     * @param cites  OpenAlex work id, to list the papers that cite it
     */
    public Page search(String topic, Integer since, boolean byDate, int page, String cites) {
        return search(topic, since, byDate, page, cites, PAGE_SIZE);
    }

    public Page search(String topic, Integer since, boolean byDate, int page, String cites, int size) {
        String key = topic + "|" + since + "|" + byDate + "|" + page + "|" + cites + "|" + size;
        Page cached = cache.get(key);
        if (cached != null && cached.fetched().plus(CACHE_TIME).isAfter(Instant.now())) {
            return cached;
        }

        Page result;
        try {
            result = openAlex(topic, since, byDate, page, cites, size);
        } catch (IOException e) {
            logger.warn("OpenAlex search failed: {}", e.getMessage());
            if (cites != null) {
                throw new ScrapingException("Citing papers are unavailable right now", e);
            }
            try {
                result = crossref(topic, since, byDate, page, size);
            } catch (IOException fallbackError) {
                throw new ScrapingException("No paper source answered", fallbackError);
            }
        }
        if (cache.size() > 200) {
            cache.clear();
        }
        cache.put(key, result);
        return result;
    }

    private Page openAlex(String topic, Integer since, boolean byDate, int page, String cites, int size)
            throws IOException {
        List<String> filters = new ArrayList<>();
        if (since != null) {
            filters.add("from_publication_date:" + since + "-01-01");
        }
        if (byDate) {
            filters.add("to_publication_date:" + LocalDate.now());
        }
        if (cites != null) {
            filters.add("cites:" + cites);
        }
        StringBuilder url = new StringBuilder("https://api.openalex.org/works?per-page=" + size + "&page=" + page
                + "&select=id,doi,display_name,publication_year,cited_by_count,authorships,"
                + "primary_location,best_oa_location,abstract_inverted_index");
        if (cites == null) {
            url.append("&search=").append(encode(topic));
        }
        if (!filters.isEmpty()) {
            url.append("&filter=").append(String.join(",", filters));
        }
        if (byDate) {
            url.append("&sort=publication_date:desc");
        }
        if (!openAlexKey.isEmpty()) {
            url.append("&api_key=").append(encode(openAlexKey));
        }

        JsonNode root = fetch(url.toString());
        List<Paper> papers = new ArrayList<>();
        for (JsonNode work : root.path("results")) {
            String title = clean(work.path("display_name").asText(""));
            String link = firstText(work.path("doi"), work.path("primary_location").path("landing_page_url"),
                    work.path("id"));
            if (title.isEmpty() || link.isEmpty() || link.length() > 2048) {
                continue;
            }
            List<String> authors = new ArrayList<>();
            work.path("authorships").forEach(a -> authors.add(a.path("author").path("display_name").asText()));
            papers.add(new Paper(title, link, authors,
                    clean(work.path("primary_location").path("source").path("display_name").asText("")),
                    work.hasNonNull("publication_year") ? work.path("publication_year").asInt() : null,
                    abstractText(work.path("abstract_inverted_index")),
                    work.path("cited_by_count").asInt(),
                    firstText(work.path("best_oa_location").path("pdf_url")),
                    work.path("id").asText("").replace("https://openalex.org/", "")));
        }
        return new Page(papers, root.path("meta").path("count").asLong(), "OpenAlex", Instant.now());
    }

    private Page crossref(String topic, Integer since, boolean byDate, int page, int size) throws IOException {
        String url = "https://api.crossref.org/works?rows=" + size + "&offset=" + (page - 1) * size
                + "&query=" + encode(topic)
                + (since == null ? "" : "&filter=from-pub-date:" + since)
                + (byDate ? "&sort=published&order=desc" : "");
        JsonNode message = fetch(url).path("message");
        List<Paper> papers = new ArrayList<>();
        for (JsonNode item : message.path("items")) {
            String title = clean(item.path("title").path(0).asText(""));
            String link = item.path("URL").asText("");
            if (title.isEmpty() || link.isEmpty()) {
                continue;
            }
            List<String> authors = new ArrayList<>();
            item.path("author").forEach(a -> authors.add(
                    (a.path("given").asText("") + " " + a.path("family").asText("")).trim()));
            int year = item.path("issued").path("date-parts").path(0).path(0).asInt(0);
            papers.add(new Paper(title, link, authors,
                    clean(item.path("container-title").path(0).asText("")),
                    year == 0 ? null : year,
                    shorten(clean(item.path("abstract").asText("")), 3000),
                    item.path("is-referenced-by-count").asInt(),
                    "", ""));
        }
        return new Page(papers, message.path("total-results").asLong(), "Crossref", Instant.now());
    }

    private JsonNode fetch(String url) throws IOException {
        String body = Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .timeout(20000)
                .ignoreContentType(true)
                .maxBodySize(0)
                .execute()
                .body();
        return objectMapper.readTree(body);
    }

    /** OpenAlex gives abstracts as word -> positions; put the words back in order. */
    private static String abstractText(JsonNode index) {
        TreeMap<Integer, String> words = new TreeMap<>();
        index.fields().forEachRemaining(entry ->
                entry.getValue().forEach(position -> words.put(position.asInt(), entry.getKey())));
        return shorten(clean(String.join(" ", words.values())), 3000);
    }

    /** Titles and abstracts can carry markup; keep the text only. */
    private static String clean(String text) {
        return Jsoup.parse(text).text().trim();
    }

    private static String firstText(JsonNode... nodes) {
        for (JsonNode node : nodes) {
            if (node.isTextual() && !node.asText().isBlank()) {
                return node.asText();
            }
        }
        return "";
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
