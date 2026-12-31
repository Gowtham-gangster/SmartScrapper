package com.smartscraper.web;

import com.smartscraper.dto.ProductItem;
import com.smartscraper.dto.SearchResultDto;
import com.smartscraper.entity.News;
import com.smartscraper.entity.Product;
import com.smartscraper.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Every page and search. Nothing about a visitor is stored here: saved items, history and
 * exports live in the visitor's own browser. The only state is a short-lived result cache.
 */
@Controller
public class PageController {

    private static final Logger logger = LoggerFactory.getLogger(PageController.class);
    private static final int PAGE_SIZE = 10;
    private static final int MAX_PAGES = 20;
    private static final long CACHE_MILLIS = 10 * 60_000;

    /** One web result as shown on the page. {@code snippet} is safe HTML with the query words in bold. */
    public record Hit(int index, String title, String url, String site, String path, String snippet, String source) {
    }

    /** One paper as shown on the page. */
    public record Result(int id, ScholarService.Paper paper, String byline, String snippet,
                         String apa, String mla, String bibtex) {
    }

    /** What the browser sends to have a list turned into a PDF. */
    public record ExportRequest(String title, List<ExportItem> items) {
    }

    public record ExportItem(String title, String url, String text, String image) {
    }

    private record Cached(Object value, long at) {
    }

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private final WebSearchService webSearch;
    private final NewsScraperService news;
    private final ImprovedProductScraperService products;
    private final ScholarService scholar;
    private final LinkPreviewService previews;
    private final SearchPdfService pdf;

    public PageController(WebSearchService webSearch, NewsScraperService news, ImprovedProductScraperService products,
                          ScholarService scholar, LinkPreviewService previews, SearchPdfService pdf) {
        this.webSearch = webSearch;
        this.news = news;
        this.products = products;
        this.scholar = scholar;
        this.previews = previews;
        this.pdf = pdf;
    }

    @GetMapping("/")
    public String landing() {
        return "index";
    }

    @GetMapping("/dashboard")
    public String dashboard() {
        return "dashboard";
    }

    @GetMapping("/saved")
    public String saved() {
        return "saved";
    }

    @GetMapping("/history")
    public String history() {
        return "history";
    }

    @GetMapping("/exports")
    public String exports() {
        return "export-history";
    }

    // ---------- Web ----------

    @GetMapping("/search")
    public String search(@RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "1") int page,
                         @RequestParam(required = false) String source,
                         Model model) {
        String query = q == null ? "" : q.trim();
        if (query.isEmpty()) {
            return "search";
        }
        WebSearchService.Response response = webSearch.find(query);
        List<SearchResultDto> all = response.results();
        // Result numbers always refer to the full list, which previews rely on.
        List<Integer> chosen = new ArrayList<>();
        Map<String, Integer> sources = new LinkedHashMap<>();
        for (int i = 0; i < all.size(); i++) {
            sources.merge(all.get(i).getSource(), 1, Integer::sum);
            if (source == null || source.equals(all.get(i).getSource())) {
                chosen.add(i);
            }
        }
        int pages = Math.max(1, (chosen.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int current = Math.min(Math.max(page, 1), pages);
        int first = (current - 1) * PAGE_SIZE;
        Pattern words = queryWords(query);

        model.addAttribute("query", query);
        model.addAttribute("hits", chosen.subList(first, Math.min(first + PAGE_SIZE, chosen.size())).stream()
                .map(i -> hit(i, all.get(i), words))
                .toList());
        model.addAttribute("sources", sources);
        model.addAttribute("source", source);
        model.addAttribute("total", all.size());
        model.addAttribute("seconds", String.format("%.2f", response.seconds()));
        model.addAttribute("limited", response.limited());
        model.addAttribute("silent", response.silent());
        model.addAttribute("page", current);
        model.addAttribute("pages", pages);
        return "search-results";
    }

    /** Takes a result number, not an address, so it can't be pointed anywhere else. */
    @GetMapping("/search/preview")
    @ResponseBody
    public LinkPreviewService.Preview webPreview(@RequestParam String q, @RequestParam("i") int index) {
        return previews.preview(at(webSearch.find(q).results(), index).getUrl());
    }

    @GetMapping("/search/aside")
    public String aside(@RequestParam String q, Model model) {
        String query = q.trim();
        WebSearchService.Topic topic = webSearch.topic(query);
        String like = topic == null ? query : topic.title();
        model.addAttribute("topic", topic);
        model.addAttribute("related", webSearch.titleSuggestions(like).stream()
                .filter(text -> !text.equalsIgnoreCase(query) && !text.equalsIgnoreCase(like))
                .limit(7)
                .toList());
        return "fragments/search-aside :: panel";
    }

    @GetMapping("/search/headlines")
    public String headlines(Model model) {
        model.addAttribute("headlines", news.headlines());
        return "fragments/headlines :: list";
    }

    @GetMapping("/search/suggest")
    @ResponseBody
    public List<String> suggest(@RequestParam String q) {
        String text = q.trim().toLowerCase();
        return text.length() < 2 ? List.of() : webSearch.titleSuggestions(text).stream().limit(8).toList();
    }

    // ---------- News ----------

    private record NewsSearch(List<News> items, LocalDateTime at) {
    }

    private NewsSearch findNews(String query) {
        return cached("news|" + query.toLowerCase(), () -> {
            try {
                List<News> found = news.search(query);
                return new NewsSearch(found, LocalDateTime.now());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        }, found -> !found.items().isEmpty());
    }

    @GetMapping("/news")
    public String newsPage() {
        return "news";
    }

    @GetMapping("/news/results")
    public String newsResults(@RequestParam String q, Model model) {
        if (q.isBlank()) {
            return "redirect:/news";
        }
        NewsSearch found = findNews(q.trim());
        model.addAttribute("query", q.trim());
        model.addAttribute("newsItems", found.items());
        model.addAttribute("searchedAt", found.at());
        return "news-results";
    }

    @GetMapping("/news/preview")
    @ResponseBody
    public LinkPreviewService.Preview newsPreview(@RequestParam String q, @RequestParam("i") int index) {
        return previews.preview(at(findNews(q.trim()).items(), index).getLink());
    }

    // ---------- Research ----------

    @GetMapping("/research")
    public String researchPage() {
        return "research";
    }

    @GetMapping("/research/results")
    public String researchResults(@RequestParam String q,
                                  @RequestParam(required = false) Integer since,
                                  @RequestParam(defaultValue = "relevance") String sort,
                                  @RequestParam(defaultValue = "1") int page,
                                  @RequestParam(required = false) String cites,
                                  Model model) {
        if (q.isBlank()) {
            return "redirect:/research";
        }
        String citedWork = work(cites);
        boolean byDate = "date".equals(sort);
        int current = Math.min(Math.max(page, 1), MAX_PAGES);

        List<Result> results = new ArrayList<>();
        long total = 0;
        String source = "";
        try {
            ScholarService.Page found = scholar.search(q.trim(), since, byDate, current, citedWork);
            for (ScholarService.Paper paper : found.papers()) {
                results.add(result(results.size(), paper));
            }
            total = found.total();
            source = found.source();
        } catch (Exception e) {
            logger.warn("Paper search failed for '{}': {}", q, e.getMessage());
            model.addAttribute("errorMessage", "The paper sources didn't answer. Please try again shortly.");
        }

        int year = Year.now().getValue();
        model.addAttribute("query", q.trim());
        model.addAttribute("results", results);
        model.addAttribute("total", String.format("%,d", total));
        model.addAttribute("source", source);
        model.addAttribute("since", since);
        model.addAttribute("sort", byDate ? "date" : "relevance");
        model.addAttribute("cites", citedWork);
        model.addAttribute("page", current);
        model.addAttribute("hasNext", current < MAX_PAGES && (long) current * 10 < total);
        model.addAttribute("years", List.of(year, year - 1, year - 4));
        return "research-results";
    }

    /** A preview image for a paper; page text is used only when there is no abstract. */
    @GetMapping("/research/preview")
    @ResponseBody
    public LinkPreviewService.Preview researchPreview(@RequestParam String q,
                                                      @RequestParam(required = false) Integer since,
                                                      @RequestParam(defaultValue = "relevance") String sort,
                                                      @RequestParam(defaultValue = "1") int page,
                                                      @RequestParam(required = false) String cites,
                                                      @RequestParam("i") int index) {
        ScholarService.Paper paper = at(scholar.search(q.trim(), since, "date".equals(sort),
                Math.min(Math.max(page, 1), MAX_PAGES), work(cites)).papers(), index);
        LinkPreviewService.Preview preview = previews.preview(paper.url());
        return paper.summary().isBlank() ? preview : new LinkPreviewService.Preview(List.of(), preview.image());
    }

    // ---------- Products ----------

    private List<Product> findProducts(String query) {
        return cached("products|" + query.toLowerCase(), () -> {
            List<Product> found = new ArrayList<>();
            for (ProductItem item : products.searchProducts(query)) {
                Product product = new Product((long) found.size(), item.getName(), item.getPrice(), item.getCurrency(),
                        item.getSource(), item.getUrl(), item.getImageUrl());
                product.setDescription(item.getDescription());
                product.setRating(item.getRating());
                product.setReviews(item.getReviews());
                product.setBrand(item.getBrand());
                product.setOriginalPrice(item.getOriginalPrice());
                found.add(product);
            }
            return found;
        }, found -> !found.isEmpty());
    }

    @GetMapping("/ecommerce")
    public String productsPage(Model model) {
        model.addAttribute("supportedSites", products.getSupportedSites());
        return "ecommerce";
    }

    @GetMapping("/ecommerce/results")
    public String productResults(@RequestParam String q, Model model) {
        if (q.isBlank()) {
            return "redirect:/ecommerce";
        }
        List<Product> found = List.of();
        try {
            found = findProducts(q.trim());
        } catch (RuntimeException e) {
            logger.warn("Product search failed for '{}': {}", q, e.getMessage());
            model.addAttribute("errorMessage", "The stores didn't answer. Please try again shortly.");
        }
        model.addAttribute("query", q.trim());
        model.addAttribute("products", found);
        model.addAttribute("resultCount", found.size());
        model.addAttribute("supportedSites", products.getSupportedSites());
        return "ecommerce-results";
    }

    @GetMapping("/ecommerce/preview")
    @ResponseBody
    public LinkPreviewService.Preview productPreview(@RequestParam String q, @RequestParam("i") int index) {
        Product product = at(findProducts(q.trim()), index);
        // Marketplaces don't want to be read by apps; their card already has a summary.
        return MarketplaceListingService.isMarketplace(product.getUrl())
                ? new LinkPreviewService.Preview(List.of(), "")
                : previews.description(product.getUrl());
    }

    /** Pages about this product on price sites, found by web search. The shops are not contacted. */
    @GetMapping("/ecommerce/elsewhere")
    public String elsewhere(@RequestParam String q, Model model) {
        List<String> words = Arrays.stream(q.trim().toLowerCase().split("\\s+"))
                .filter(word -> !word.matches("mobiles?|phones?|smartphones?|[45]g|price|buy|online|india"))
                .toList();
        String product = String.join(" ", words);
        model.addAttribute("listings", words.isEmpty() ? List.of()
                : webSearch.find(product + " price amazon flipkart").results().stream()
                .filter(result -> result.getUrl().matches(
                        "https?://([a-z0-9-]+\\.)*(smartprix\\.com|91mobiles\\.com|gadgets360\\.com"
                                + "|gsmarena\\.com|mysmartprice\\.com)/.*"))
                .filter(result -> words.stream().allMatch(word -> result.getTitle().toLowerCase()
                        .matches(".*(?<![a-z0-9])" + Pattern.quote(word) + "(?![a-z0-9]).*")))
                .limit(8)
                .toList());
        return "fragments/listings :: panel";
    }

    // ---------- PDF export ----------

    /** All results of a web search, with images. */
    @PostMapping("/export/web")
    public ResponseEntity<byte[]> exportWeb(@RequestParam String q) throws InterruptedException {
        return asPdf(q.trim(), webSearch.find(q).results());
    }

    /** The first 50 papers for the current filters. */
    @PostMapping("/export/research")
    public ResponseEntity<byte[]> exportResearch(@RequestParam String q,
                                                 @RequestParam(required = false) Integer since,
                                                 @RequestParam(defaultValue = "relevance") String sort,
                                                 @RequestParam(required = false) String cites) throws InterruptedException {
        List<SearchResultDto> results = scholar
                .search(q.trim(), since, "date".equals(sort), 1, work(cites), 50)
                .papers().stream()
                .map(paper -> {
                    Result shown = result(0, paper);
                    return item(paper.title(), paper.url(), shown.byline()
                            + (paper.citedBy() == null ? "" : " · Cited by " + paper.citedBy())
                            + (shown.snippet().isEmpty() ? "" : "\n\n" + shown.snippet()), "");
                })
                .toList();
        return asPdf(q.trim(), results);
    }

    /** A list the browser already holds: news, products or saved items. */
    @PostMapping("/export/pdf")
    public ResponseEntity<byte[]> exportList(@RequestBody ExportRequest request) throws InterruptedException {
        List<SearchResultDto> results = request.items() == null ? List.of() : request.items().stream()
                .filter(entry -> entry.url() != null && entry.url().matches("(?i)https?://.+"))
                .limit(200)
                .map(entry -> item(entry.title(), entry.url(), entry.text(),
                        // Empty, not null, so the export doesn't go and read a marketplace page.
                        MarketplaceListingService.isMarketplace(entry.url()) ? "" : entry.image()))
                .toList();
        return asPdf(request.title() == null ? "Saved items" : request.title(), results);
    }

    private static SearchResultDto item(String title, String url, String text, String image) {
        SearchResultDto result = new SearchResultDto();
        result.setTitle(title == null ? url : title);
        result.setUrl(url);
        result.setSnippet(text == null ? "" : text);
        result.setImageUrl(image == null ? "" : image);
        result.setKeepSnippet(true);
        return result;
    }

    private ResponseEntity<byte[]> asPdf(String title, List<SearchResultDto> results) throws InterruptedException {
        if (results.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Nothing to export");
        }
        String name = title.replaceAll("[^\\p{L}\\p{N}]+", "-");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(name + ".pdf", StandardCharsets.UTF_8).build().toString())
                .body(pdf.build(title, results));
    }

    // ---------- Helpers ----------

    @SuppressWarnings("unchecked")
    private <T> T cached(String key, Supplier<T> load, java.util.function.Predicate<T> keep) {
        Cached hit = cache.get(key);
        if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_MILLIS) {
            return (T) hit.value();
        }
        T value = load.get();
        if (keep.test(value)) {
            if (cache.size() > 200) {
                cache.clear();
            }
            cache.put(key, new Cached(value, System.currentTimeMillis()));
        }
        return value;
    }

    private static <T> T at(List<T> list, int index) {
        if (index < 0 || index >= list.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return list.get(index);
    }

    private static String work(String cites) {
        return cites != null && cites.matches("W\\d+") ? cites : null;
    }

    private static Pattern queryWords(String query) {
        String words = Arrays.stream(query.split("\\s+"))
                .filter(word -> word.length() > 1)
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        // Whole words only, so "ai" is not picked out of "brainstorming".
        return words.isEmpty() ? null : Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + words + ")(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static Hit hit(int index, SearchResultDto result, Pattern words) {
        String site = result.getDisplayUrl();
        String path = "";
        try {
            URI uri = URI.create(result.getUrl());
            if (uri.getHost() != null) {
                site = uri.getHost().replaceFirst("^www\\.", "");
                path = Arrays.stream(uri.getPath().split("/"))
                        .filter(part -> !part.isBlank())
                        .map(part -> " › " + part)
                        .collect(Collectors.joining());
                if (path.length() > 60) {
                    path = path.substring(0, 57) + "...";
                }
            }
        } catch (IllegalArgumentException e) {
            // keep the plain display address
        }
        return new Hit(index, result.getTitle(), result.getUrl(), site, path, bold(result.getSnippet(), words), result.getSource());
    }

    /** Escapes the text piece by piece, so only our own bold tags are real HTML. */
    private static String bold(String text, Pattern words) {
        if (words == null) {
            return HtmlUtils.htmlEscape(text);
        }
        StringBuilder out = new StringBuilder();
        Matcher matcher = words.matcher(text);
        int last = 0;
        while (matcher.find()) {
            out.append(HtmlUtils.htmlEscape(text.substring(last, matcher.start())))
                    .append("<b>").append(HtmlUtils.htmlEscape(matcher.group())).append("</b>");
            last = matcher.end();
        }
        return out.append(HtmlUtils.htmlEscape(text.substring(last))).toString();
    }

    private static Result result(int id, ScholarService.Paper paper) {
        List<String> authors = paper.authors();
        String names = authors.size() > 4
                ? String.join(", ", authors.subList(0, 4)) + " et al."
                : String.join(", ", authors);
        List<String> byline = new ArrayList<>();
        if (!names.isEmpty()) {
            byline.add(names);
        }
        if (!paper.venue().isEmpty() && paper.year() != null) {
            byline.add(paper.venue() + ", " + paper.year());
        } else if (!paper.venue().isEmpty()) {
            byline.add(paper.venue());
        } else if (paper.year() != null) {
            byline.add(String.valueOf(paper.year()));
        }
        String summary = paper.summary();
        String snippet = summary.length() > 900 ? summary.substring(0, summary.lastIndexOf(' ', 900)) + "…" : summary;
        return new Result(id, paper, String.join(" - ", byline), snippet, apa(paper), mla(paper), bibtex(paper));
    }

    private static String apa(ScholarService.Paper paper) {
        String authors = paper.authors().size() > 20
                ? String.join(", ", paper.authors().subList(0, 19)) + ", et al."
                : String.join(", ", paper.authors());
        return (authors.isEmpty() ? "" : authors + " ")
                + "(" + (paper.year() == null ? "n.d." : paper.year()) + "). "
                + paper.title() + "."
                + (paper.venue().isEmpty() ? "" : " " + paper.venue() + ".")
                + " " + paper.url();
    }

    private static String mla(ScholarService.Paper paper) {
        String authors = paper.authors().isEmpty() ? ""
                : paper.authors().get(0) + (paper.authors().size() > 1 ? ", et al. " : ". ");
        return authors + "\"" + paper.title() + ".\""
                + (paper.venue().isEmpty() ? "" : " " + paper.venue() + ",")
                + (paper.year() == null ? "" : " " + paper.year() + ",")
                + " " + paper.url() + ".";
    }

    private static String bibtex(ScholarService.Paper paper) {
        String first = paper.authors().isEmpty() ? "paper"
                : paper.authors().get(0).replaceAll(".*\\s", "").replaceAll("[^\\p{L}]", "").toLowerCase();
        return "@article{" + first + (paper.year() == null ? "" : paper.year()) + ",\n"
                + "  title   = {" + paper.title() + "},\n"
                + "  author  = {" + String.join(" and ", paper.authors()) + "},\n"
                + "  journal = {" + paper.venue() + "},\n"
                + "  year    = {" + (paper.year() == null ? "" : paper.year()) + "},\n"
                + "  url     = {" + paper.url() + "}\n}";
    }
}
