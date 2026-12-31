package com.smartscraper.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartscraper.dto.SearchResultDto;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * Web search merged from several sources that allow an app to query them:
 * DuckDuckGo's HTML pages, Wikipedia, Bing's news feed, Marginalia and Hacker News.
 * Google, Bing web, Yahoo, Brave and others forbid automated search. When
 * DuckDuckGo answers with a bot challenge we stop asking it for a while; we never
 * try to get past the challenge.
 */
@Service
public class WebSearchService {

    private static final Logger logger = LoggerFactory.getLogger(WebSearchService.class);
    private static final int TIMEOUT = 12000;
    private static final String BROWSER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";
    private static final String APP_AGENT = "SmartScraper/1.0 (Educational Research Tool)";
    private static final Duration CACHE_TIME = Duration.ofMinutes(10);
    private static final Duration BACK_OFF = Duration.ofMinutes(10);

    /** {@code limited} means DuckDuckGo gave nothing, so only the other sources are shown. */
    public record Response(List<SearchResultDto> results, boolean limited, List<String> silent,
                           double seconds, Instant fetched) {
    }

    @FunctionalInterface
    private interface Source {
        List<SearchResultDto> search(String query) throws Exception;
    }

    private final NewsScraperService newsService;
    private final ExecutorService executor = Executors.newFixedThreadPool(10);

    public WebSearchService(NewsScraperService newsService) {
        this.newsService = newsService;
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, Response> cache = new ConcurrentHashMap<>();
    private volatile Instant blockedUntil = Instant.EPOCH;

    public List<SearchResultDto> search(String query) {
        return find(query).results();
    }

    public Response find(String query) {
        String key = query.trim().toLowerCase();
        Response cached = cache.get(key);
        if (cached != null && cached.fetched().plus(CACHE_TIME).isAfter(Instant.now())) {
            return cached;
        }

        long started = System.currentTimeMillis();
        Map<String, Source> sources = new LinkedHashMap<>();
        sources.put("DuckDuckGo", this::duckDuckGo);
        sources.put("Wikipedia", this::wikipedia);
        sources.put("News", this::news);
        sources.put("Marginalia", this::marginalia);
        sources.put("Hacker News", this::hackerNews);

        List<Callable<List<SearchResultDto>>> tasks = new ArrayList<>();
        Set<String> failed = ConcurrentHashMap.newKeySet();
        sources.forEach((name, source) -> tasks.add(() -> {
            try {
                List<SearchResultDto> found = source.search(query);
                found.forEach(result -> result.setSource(name));
                return found;
            } catch (Exception e) {
                logger.warn("{} search failed: {}", name, e.getMessage());
                failed.add(name);
                return List.of();
            }
        }));
        List<List<SearchResultDto>> answers = new ArrayList<>();
        try {
            for (Future<List<SearchResultDto>> future : executor.invokeAll(tasks, 27, TimeUnit.SECONDS)) {
                try {
                    answers.add(future.get());
                } catch (ExecutionException | CancellationException e) {
                    answers.add(List.of());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        List<SearchResultDto> results = merge(answers);
        boolean limited = answers.isEmpty() || answers.get(0).isEmpty();
        List<String> silent = sources.keySet().stream()
                .filter(name -> failed.contains(name))
                .toList();
        double seconds = (System.currentTimeMillis() - started) / 1000.0;
        Response response = new Response(results, limited, silent, seconds, Instant.now());
        if (!results.isEmpty()) {
            if (cache.size() > 200) {
                cache.clear();
            }
            // An incomplete answer is kept only briefly, so the missing sources get another try.
            cache.put(key, limited || !silent.isEmpty()
                    ? new Response(results, limited, silent, seconds,
                    Instant.now().minus(CACHE_TIME).plus(Duration.ofMinutes(2)))
                    : response);
        }
        return response;
    }

    /**
     * Three DuckDuckGo results, then one from each other source, and so on. The
     * same page found twice is listed once.
     */
    private static List<SearchResultDto> merge(List<List<SearchResultDto>> answers) {
        List<SearchResultDto> merged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int[] next = new int[answers.size()];
        boolean added = true;
        while (added) {
            added = false;
            for (int s = 0; s < answers.size(); s++) {
                for (int taken = 0; taken < (s == 0 ? 3 : 1) && next[s] < answers.get(s).size(); ) {
                    SearchResultDto result = answers.get(s).get(next[s]++);
                    added = true;
                    String address = result.getUrl()
                            .replaceFirst("^https?://(www\\.)?", "")
                            .replaceFirst("[/#]+$", "")
                            .toLowerCase();
                    if (seen.add(address)) {
                        merged.add(result);
                        taken++;
                    }
                }
            }
        }
        return merged;
    }

    private List<SearchResultDto> news(String query) throws Exception {
        return newsService.searchFeed(query).stream()
                .map(item -> result(item.getTitle(), item.getLink(), item.getSummary()))
                .toList();
    }

    /** An independent index of smaller sites; "public" is its open API key (non-commercial use). */
    private List<SearchResultDto> marginalia(String query) throws IOException {
        List<SearchResultDto> results = new ArrayList<>();
        for (JsonNode item : json("https://api.marginalia.nu/public/search/"
                + encode(query).replace("+", "%20") + "?count=20").path("results")) {
            add(results, item.path("title").asText(), item.path("url").asText(), item.path("description").asText());
        }
        return results;
    }

    private List<SearchResultDto> hackerNews(String query) throws IOException {
        List<SearchResultDto> results = new ArrayList<>();
        for (JsonNode hit : json("https://hn.algolia.com/api/v1/search?tags=story&hitsPerPage=10&query="
                + encode(query)).path("hits")) {
            add(results, hit.path("title").asText(), hit.path("url").asText(""),
                    "Discussed on Hacker News: " + hit.path("points").asInt() + " points, "
                            + hit.path("num_comments").asInt() + " comments.");
        }
        return results;
    }

    private JsonNode json(String url) throws IOException {
        return objectMapper.readTree(Jsoup.connect(url)
                .userAgent(APP_AGENT)
                .timeout(TIMEOUT)
                .ignoreContentType(true)
                .execute()
                .body());
    }

    private static void add(List<SearchResultDto> results, String title, String url, String snippet) {
        if (!title.isBlank() && url.startsWith("http")) {
            results.add(result(title, url, Jsoup.parse(snippet).text()));
        }
    }

    /** The first page of results, then the next one through the page's own "Next" form. */
    private List<SearchResultDto> duckDuckGo(String query) throws IOException {
        List<SearchResultDto> results = new ArrayList<>();
        if (Instant.now().isBefore(blockedUntil)) {
            return results;
        }
        Document page = duckDuckGoPage(Jsoup.connect("https://html.duckduckgo.com/html/?q=" + encode(query)));
        if (page == null) {
            return results;
        }
        read(page, results);

        Element form = page.select("div.nav-link form").last();
        if (form != null && !results.isEmpty()) {
            Connection next = Jsoup.connect("https://html.duckduckgo.com/html/").method(Connection.Method.POST);
            form.select("input[name]").forEach(input -> next.data(input.attr("name"), input.attr("value")));
            Document second = duckDuckGoPage(next);
            if (second != null) {
                read(second, results);
            }
        }
        return results;
    }

    /** Null when DuckDuckGo declines; it then isn't asked again for a while. */
    private Document duckDuckGoPage(Connection request) throws IOException {
        Connection.Response reply = request
                .userAgent(BROWSER_AGENT)
                .timeout(TIMEOUT)
                .referrer("https://duckduckgo.com/")
                .ignoreHttpErrors(true)
                .execute();
        if (reply.statusCode() != 200) {
            logger.warn("DuckDuckGo answered {}; not asking again for {} minutes",
                    reply.statusCode(), BACK_OFF.toMinutes());
            blockedUntil = Instant.now().plus(BACK_OFF);
            return null;
        }
        return reply.parse();
    }

    private void read(Document page, List<SearchResultDto> results) {
        for (Element element : page.select("div.result:not(.result--ad)")) {
            Element title = element.selectFirst("a.result__a");
            if (title == null) {
                continue;
            }
            Element snippet = element.selectFirst("a.result__snippet");
            results.add(result(title.text(), directUrl(title.attr("href")), snippet == null ? "" : snippet.text()));
        }
    }

    private List<SearchResultDto> wikipedia(String query) throws IOException {
        String body = Jsoup.connect("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json"
                        + "&srlimit=10&srsearch=" + encode(query))
                .userAgent(APP_AGENT)
                .timeout(TIMEOUT)
                .ignoreContentType(true)
                .execute()
                .body();
        List<SearchResultDto> results = new ArrayList<>();
        for (JsonNode item : objectMapper.readTree(body).path("query").path("search")) {
            String title = item.path("title").asText();
            String url = "https://en.wikipedia.org/wiki/" + encode(title.replace(' ', '_'));
            results.add(result(title, url, Jsoup.parse(item.path("snippet").asText()).text()));
        }
        return results;
    }

    /** The article Wikipedia considers closest to a query. */
    public record Topic(String title, String description, String summary, String image, String url) {
    }

    /** Null when there is no article, or Wikipedia can't be reached. */
    public Topic topic(String query) {
        try {
            String body = Jsoup.connect("https://en.wikipedia.org/w/api.php?action=query&format=json&generator=search"
                            + "&gsrlimit=1&prop=extracts%7Cpageimages%7Cinfo%7Cdescription&exintro=1&explaintext=1"
                            + "&exsentences=4&piprop=thumbnail&pithumbsize=640&inprop=url&gsrsearch=" + encode(query))
                    .userAgent(APP_AGENT)
                    .timeout(6000)
                    .ignoreContentType(true)
                    .execute()
                    .body();
            for (JsonNode page : objectMapper.readTree(body).path("query").path("pages")) {
                String title = page.path("title").asText();
                String description = page.path("description").asText("");
                String summary = page.path("extract").asText("").trim();
                // Wikipedia always offers something; only show it if it is about the query.
                if (!mentions(title + " " + description + " " + summary, query)) {
                    return null;
                }
                return new Topic(title, description, brief(summary),
                        page.path("thumbnail").path("source").asText(""), page.path("fullurl").asText());
            }
        } catch (IOException e) {
            logger.debug("No topic summary: {}", e.getMessage());
        }
        return null;
    }

    /** True when every telling word of the query appears in the text. */
    static boolean mentions(String text, String query) {
        String haystack = text.toLowerCase();
        return Arrays.stream(query.toLowerCase().split("\\s+"))
                .filter(word -> !word.matches("movie|film|update|updates|news|latest|new|the|a|an|of|and|in|on|for|to|mobiles?|phones?|[45]g"))
                .map(word -> word.length() > 3 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word)
                .allMatch(word -> java.util.regex.Pattern
                        .compile("(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(word) + "(s|es)?(?![\\p{L}\\p{N}])")
                        .matcher(haystack)
                        .find());
    }

    /** Titles that start like the text typed so far, for the suggestion list. */
    public List<String> titleSuggestions(String text) {
        try {
            String body = Jsoup.connect("https://en.wikipedia.org/w/api.php?action=opensearch&namespace=0"
                            + "&limit=8&format=json&search=" + encode(text))
                    .userAgent(APP_AGENT)
                    .timeout(3000)
                    .ignoreContentType(true)
                    .execute()
                    .body();
            List<String> titles = new ArrayList<>();
            objectMapper.readTree(body).path(1).forEach(title -> titles.add(title.asText().toLowerCase()));
            return titles;
        } catch (IOException e) {
            logger.debug("No title suggestions: {}", e.getMessage());
            return List.of();
        }
    }

    private static SearchResultDto result(String title, String url, String snippet) {
        SearchResultDto result = new SearchResultDto();
        result.setTitle(title);
        result.setUrl(url);
        result.setSnippet(snippet);
        result.setDisplayUrl(url.replaceFirst("^https?://(www\\.)?", ""));
        return result;
    }

    /** DuckDuckGo links go through a redirect that carries the real address in "uddg". */
    private static String directUrl(String href) {
        int start = href.indexOf("uddg=");
        if (start < 0) {
            return href.startsWith("//") ? "https:" + href : href;
        }
        int end = href.indexOf('&', start);
        return URLDecoder.decode(href.substring(start + 5, end < 0 ? href.length() : end), StandardCharsets.UTF_8);
    }

    private static String brief(String text) {
        if (text.length() <= 420) {
            return text;
        }
        int stop = text.lastIndexOf(". ", 420);
        return stop > 150 ? text.substring(0, stop + 1) : text.substring(0, 420) + "…";
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
