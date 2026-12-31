package com.smartscraper.service;

import com.smartscraper.entity.News;
import com.smartscraper.exception.ScrapingException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * News search over RSS feeds: Bing News for the query itself, plus a few
 * publishers' own feeds filtered by the same words.
 * Expects query format: {@code <searchHistoryId>|<keyword>}
 */
@Service
public class NewsScraperService {

    private static final Logger logger = LoggerFactory.getLogger(NewsScraperService.class);
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_RESULTS = 50;
    private static final String USER_AGENT = "SmartScraper/1.0 (Educational Research Tool)";
    private static final String SEARCH_FEED = "https://www.bing.com/news/search?format=rss&q=";

    private static final Map<String, String> PUBLISHER_FEEDS = Map.of(
            "BBC", "https://feeds.bbci.co.uk/news/rss.xml",
            "The Hindu", "https://www.thehindu.com/news/feeder/default.rss",
            "Times of India", "https://timesofindia.indiatimes.com/rssfeedstopstories.cms",
            "NDTV", "https://feeds.feedburner.com/ndtvnews-top-stories",
            "TechCrunch", "https://techcrunch.com/feed/");

    private final ExecutorService executor = Executors.newFixedThreadPool(6);

    /** News articles for a query, for merging into web search results. */
    public List<News> searchFeed(String query) throws Exception {
        return readFeed("Bing News", SEARCH_FEED + URLEncoder.encode(query, StandardCharsets.UTF_8));
    }

    private volatile List<News> headlines = List.of();
    private volatile long headlinesAt;

    /** A few current headlines for the search page, refreshed at most every ten minutes. */
    public List<News> headlines() {
        if (headlines.isEmpty() || System.currentTimeMillis() - headlinesAt > 600_000) {
            try {
                headlines = readFeed("BBC", PUBLISHER_FEEDS.get("BBC")).stream().limit(6).toList();
                headlinesAt = System.currentTimeMillis();
            } catch (Exception e) {
                logger.warn("Headlines unavailable: {}", e.getMessage());
            }
        }
        return headlines;
    }

    /** Articles matching every word, newest first, from several feeds. */
    public List<News> search(String keyword) throws InterruptedException {
        List<Pattern> terms = Arrays.stream(keyword.split("\\s+"))
                .map(term -> Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + "(?![\\p{L}\\p{N}])",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                .toList();

        List<Callable<List<News>>> tasks = new ArrayList<>();
        String encoded = URLEncoder.encode(keyword, StandardCharsets.UTF_8);
        tasks.add(() -> readFeed("Bing News", SEARCH_FEED + encoded));
        PUBLISHER_FEEDS.forEach((name, url) -> tasks.add(() -> readFeed(name, url).stream()
                .filter(news -> matchesAll(news, terms))
                .toList()));

        Map<String, News> byTitle = new LinkedHashMap<>();
        int answered = 0;
        for (Future<List<News>> future : executor.invokeAll(tasks, TIMEOUT_MS + 2000L, TimeUnit.MILLISECONDS)) {
            try {
                List<News> items = future.get();
                answered++;
                for (News news : items) {
                    byTitle.putIfAbsent(news.getTitle().toLowerCase().replaceAll("[^\\p{L}\\p{N}]", ""), news);
                }
            } catch (ExecutionException | CancellationException e) {
                logger.warn("News feed failed: {}", e.getMessage());
            }
        }

        // Say the search failed instead of reporting "0 articles" when nothing could be reached.
        if (answered == 0) {
            throw new ScrapingException("No news feed answered");
        }

        LocalDate today = LocalDate.now();
        List<News> results = new ArrayList<>(byTitle.values());
        for (News news : results) {
            int score = 0;
            if (terms.stream().anyMatch(t -> t.matcher(news.getTitle()).find())) score += 60;
            if (terms.stream().anyMatch(t -> t.matcher(news.getSummary()).find())) score += 30;
            if (news.getPublishedDate() != null && news.getPublishedDate().toLocalDate().equals(today)) score += 10;
            news.setRelevanceScore(score);
        }
        results.sort(Comparator
                .comparing(News::getPublishedDate, Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder())));

        Set<String> links = new HashSet<>();
        return results.stream()
                .filter(news -> links.add(news.getLink()))
                .limit(MAX_RESULTS)
                .toList();
    }

    private boolean matchesAll(News news, List<Pattern> terms) {
        String text = news.getTitle() + " " + news.getSummary();
        return terms.stream().allMatch(t -> t.matcher(text).find());
    }

    private List<News> readFeed(String feedName, String url) throws Exception {
        org.jsoup.nodes.Document feed = Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .timeout(TIMEOUT_MS)
                .ignoreContentType(true)
                .parser(Parser.xmlParser())
                .get();

        List<News> items = new ArrayList<>();
        for (Element item : feed.select("item")) {
            String title = text(item, "title");
            String link = articleLink(text(item, "link"));
            if (title.isEmpty() || !link.startsWith("http") || link.length() > 2048) {
                continue;
            }
            // Search results name the original publisher in <News:Source>.
            String source = text(item, "News|Source");
            News news = new News();
            news.setTitle(shorten(title, 500));
            news.setLink(link);
            news.setSource(source.isEmpty() ? feedName : shorten(source, 255));
            news.setSummary(shorten(Jsoup.parse(text(item, "description")).text(), 300));
            news.setPublishedDate(parseDate(text(item, "pubDate")));
            news.setImageUrl(imageUrl(item));
            items.add(news);
        }
        logger.info("{} feed returned {} items", feedName, items.size());
        return items;
    }

    private static String text(Element item, String selector) {
        Element found = item.selectFirst(selector);
        return found == null ? "" : found.text().trim();
    }

    /** Bing wraps article links in a redirect that carries the real address in "url". */
    private static String articleLink(String link) {
        if (link.contains("bing.com/news/apiclick")) {
            String query = URI.create(link).getRawQuery();
            for (String pair : query.split("&")) {
                if (pair.startsWith("url=")) {
                    return URLDecoder.decode(pair.substring(4), StandardCharsets.UTF_8);
                }
            }
        }
        return link;
    }

    private static String imageUrl(Element item) {
        String bing = text(item, "News|Image");
        if (!bing.isEmpty()) {
            return bing.replaceFirst("^http:", "https:");
        }
        Element media = item.selectFirst("media|thumbnail[url], media|content[url], enclosure[type^=image][url]");
        return media == null || media.attr("url").length() > 2048 ? null : media.attr("url");
    }

    private static LocalDateTime parseDate(String value) {
        for (DateTimeFormatter format : List.of(DateTimeFormatter.RFC_1123_DATE_TIME,
                DateTimeFormatter.ISO_OFFSET_DATE_TIME)) {
            try {
                return OffsetDateTime.parse(value, format)
                        .atZoneSameInstant(ZoneId.systemDefault())
                        .toLocalDateTime();
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        return null;
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }
}
