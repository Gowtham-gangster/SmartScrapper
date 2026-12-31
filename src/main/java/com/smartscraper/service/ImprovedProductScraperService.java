package com.smartscraper.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartscraper.dto.ProductItem;
import com.smartscraper.exception.ScrapingException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * Product search across several Indian online stores at once.
 * <p>
 * Only stores whose robots.txt allows their search pages, and that answer a client
 * identifying itself honestly, are listed. Amazon, Flipkart, eBay, Etsy, Walmart and
 * others block or forbid automated search, so they are left out.
 */
@Service
public class ImprovedProductScraperService {

    private static final Logger logger = LoggerFactory.getLogger(ImprovedProductScraperService.class);
    private static final int TIMEOUT_MS = 15000;
    private static final int PER_STORE = 24;
    private static final String USER_AGENT = "SmartScraper/1.0 (Educational Research Tool)";
    // Words that describe the request rather than the product; stores match on them badly.
    private static final Set<String> FILLER = Set.of("mobile", "mobiles", "phone", "phones",
            "smartphone", "smartphones", "4g", "5g", "buy", "price", "prices", "online", "india", "new", "latest");

    @FunctionalInterface
    private interface Store {
        List<ProductItem> search(String encodedQuery) throws IOException;
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ExecutorService executor = Executors.newFixedThreadPool(8);
    private final Map<String, Store> stores = new LinkedHashMap<>();

    private final MarketplaceListingService marketplaces;

    public ImprovedProductScraperService(MarketplaceListingService marketplaces) {
        this.marketplaces = marketplaces;
        stores.put("Snapdeal", this::snapdeal);
        stores.put("Poorvika", this::poorvika);
        stores.put("MD Computers", this::mdComputers);
        stores.put("Prime ABGB", this::primeAbgb);
        stores.put("boAt", q -> shopify("https://www.boat-lifestyle.com", "boAt", q));
        stores.put("Headphone Zone", q -> shopify("https://www.headphonezone.in", "Headphone Zone", q));
    }

    /**
     * Search every store in parallel. The list alternates between stores, each in
     * its own order of relevance.
     */
    public List<ProductItem> searchProducts(String query) {
        String useful = Arrays.stream(query.trim().split("\\s+"))
                .filter(word -> !FILLER.contains(word.toLowerCase(Locale.ROOT)))
                .collect(java.util.stream.Collectors.joining(" "));
        String searched = useful.isEmpty() ? query.trim() : useful;
        String encoded = URLEncoder.encode(searched, StandardCharsets.UTF_8);
        List<Callable<List<ProductItem>>> tasks = new ArrayList<>();
        stores.forEach((name, store) -> tasks.add(() -> {
            try {
                List<ProductItem> found = store.search(encoded);
                found.forEach(item -> item.setSource(name));
                logger.info("{} returned {} products", name, found.size());
                return found;
            } catch (Exception e) {
                logger.warn("{} search failed: {}", name, e.getMessage());
                throw e;
            }
        }));

        List<List<ProductItem>> perStore = new ArrayList<>();
        try {
            for (Future<List<ProductItem>> future : executor.invokeAll(tasks, TIMEOUT_MS + 3000L, TimeUnit.MILLISECONDS)) {
                try {
                    perStore.add(future.get());
                } catch (ExecutionException | CancellationException e) {
                    // already logged; the other stores still count
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            perStore.addAll(marketplaces.find(searched));
        } catch (Exception e) {
            logger.warn("Marketplace pages unavailable: {}", e.getMessage());
        }
        if (perStore.isEmpty()) {
            throw new ScrapingException("No store answered");
        }

        List<ProductItem> products = new ArrayList<>();
        for (int i = 0; i < PER_STORE; i++) {
            for (List<ProductItem> list : perStore) {
                if (i < list.size()) {
                    products.add(list.get(i));
                }
            }
        }
        // Some store searches are loose, so names containing every query word go first.
        String[] words = searched.toLowerCase(Locale.ROOT).split("\\s+");
        products.sort(Comparator.comparing((ProductItem product) -> {
            String name = product.getName().toLowerCase(Locale.ROOT);
            // Ignore a plural "s", so "headphones" also matches "headphone".
            return !Arrays.stream(words).allMatch(word -> name.contains(
                    word.length() > 3 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word));
        }));
        return products;
    }

    public List<String> getSupportedSites() {
        return List.copyOf(stores.keySet());
    }

    private List<ProductItem> snapdeal(String q) throws IOException {
        List<ProductItem> products = new ArrayList<>();
        for (Element card : page("https://www.snapdeal.com/search?keyword=" + q).select("div.product-tuple-listing")) {
            Element title = card.selectFirst("p.product-title");
            Element price = card.selectFirst("span.product-price[data-price]");
            Element link = card.selectFirst("a.dp-widget-link[href]");
            if (title == null || price == null || link == null) {
                continue;
            }
            ProductItem product = item(title.text(), link.absUrl("href"), money(price.attr("data-price")),
                    money(text(card, "span.product-desc-price")), image(card.selectFirst("img.product-image")));
            Element stars = card.selectFirst("div.filled-stars");
            if (stars != null) {
                String width = stars.attr("style").replaceAll("[^0-9.]", "");
                if (!width.isEmpty()) {
                    product.setRating(rating(Double.parseDouble(width) / 20));
                }
            }
            product.setReviews(text(card, "p.product-rating-count").replaceAll("[^0-9]", ""));
            add(products, product);
        }
        return products;
    }

    private List<ProductItem> mdComputers(String q) throws IOException {
        List<ProductItem> products = new ArrayList<>();
        for (Element card : page("https://mdcomputers.in/index.php?route=product/search&search=" + q)
                .select("div.product-grid-item")) {
            Element link = card.selectFirst("h3.product-entities-title a");
            if (link == null) {
                continue;
            }
            Element now = card.selectFirst("span.price .ins .amount");
            if (now == null) {
                now = card.selectFirst("span.price .amount");
            }
            add(products, item(link.text(), link.absUrl("href"), money(now == null ? "" : now.text()),
                    money(text(card, "span.price .del .amount")), image(card.selectFirst("img"))));
        }
        return products;
    }

    private List<ProductItem> primeAbgb(String q) throws IOException {
        List<ProductItem> products = new ArrayList<>();
        for (Element card : page("https://www.primeabgb.com/?post_type=product&s=" + q).select("div.product.type-product")) {
            Element link = card.selectFirst("h3.product-title a");
            if (link == null) {
                continue;
            }
            Element now = card.selectFirst("span.price ins .amount");
            if (now == null) {
                now = card.selectFirst("span.price .amount");
            }
            add(products, item(link.text(), link.absUrl("href"), money(now == null ? "" : now.text()),
                    money(text(card, "span.price del .amount")), image(card.selectFirst("img"))));
        }
        return products;
    }

    private List<ProductItem> poorvika(String q) throws IOException {
        Element data = page("https://www.poorvika.com/s?q=" + q).selectFirst("script#__NEXT_DATA__");
        if (data == null) {
            return List.of();
        }
        List<ProductItem> products = new ArrayList<>();
        for (JsonNode hit : objectMapper.readTree(data.data())
                .path("props").path("pageProps").path("data").path("results").path(0).path("hits")) {
            JsonNode doc = hit.path("document");
            BigDecimal listed = money(doc.path("price").asText(""));
            BigDecimal offer = money(doc.path("special_price").asText(""));
            ProductItem product = item(doc.path("name").asText(""),
                    "https://www.poorvika.com/" + doc.path("slug").asText("") + "/p",
                    offer != null ? offer : listed, listed, doc.path("image").asText(null));
            product.setBrand(doc.path("brand_name").asText(""));
            double stars = doc.path("star_rating").asDouble(0);
            if (stars > 0) {
                product.setRating(rating(stars));
                product.setReviews(doc.path("review_count").asText(""));
            }
            add(products, product);
        }
        return products;
    }

    /** Shopify stores offer a JSON product suggestion feed, ten items at most. */
    private List<ProductItem> shopify(String site, String storeName, String q) throws IOException {
        String body = Jsoup.connect(site + "/search/suggest.json?resources[type]=product&resources[limit]=10&q=" + q)
                .userAgent(USER_AGENT)
                .timeout(TIMEOUT_MS)
                .ignoreContentType(true)
                .execute()
                .body();
        List<ProductItem> products = new ArrayList<>();
        for (JsonNode found : objectMapper.readTree(body).path("resources").path("results").path("products")) {
            if (!found.path("available").asBoolean(true)) {
                continue;
            }
            String path = found.path("url").asText("").replaceAll("\\?.*", "");
            ProductItem product = item(found.path("title").asText(""), site + path,
                    money(found.path("price").asText("")), money(found.path("compare_at_price_max").asText("")),
                    found.path("image").asText(null));
            // boAt's vendor field is an internal account name rather than a brand.
            product.setBrand("boAt".equals(storeName) ? "boAt" : found.path("vendor").asText(""));
            add(products, product);
        }
        return products;
    }

    private Document page(String url) throws IOException {
        return Jsoup.connect(url).userAgent(USER_AGENT).timeout(TIMEOUT_MS).maxBodySize(0).get();
    }

    private static void add(List<ProductItem> products, ProductItem product) {
        if (products.size() < PER_STORE && product.getPrice() != null && !product.getName().isBlank()
                && product.getUrl().length() <= 2048) {
            products.add(product);
        }
    }

    private static ProductItem item(String name, String url, BigDecimal price, BigDecimal original, String imageUrl) {
        ProductItem product = new ProductItem();
        product.setName(name.length() > 500 ? name.substring(0, 500) : name);
        product.setUrl(url);
        product.setPrice(price);
        // A "was" price only means something when it is higher than the current one.
        product.setOriginalPrice(original != null && price != null && original.compareTo(price) > 0 ? original : null);
        product.setCurrency("₹");
        product.setImageUrl(imageUrl == null || imageUrl.isBlank() || imageUrl.length() > 2048 ? null : imageUrl);
        return product;
    }

    private static String image(Element img) {
        if (img == null) {
            return null;
        }
        for (String attribute : new String[]{"data-src", "data-lazy-src", "src"}) {
            String value = img.absUrl(attribute);
            if (value.startsWith("http")) {
                return value;
            }
        }
        return null;
    }

    private static String text(Element card, String selector) {
        Element found = card.selectFirst(selector);
        return found == null ? "" : found.text();
    }

    private static String rating(double stars) {
        return String.format(Locale.ROOT, "%.1f", stars);
    }

    /** Reads "Rs. 2,199", "₹1,599" or "1499.00"; null when there is no positive amount. */
    private static BigDecimal money(String text) {
        String digits = text.replaceAll("(?i)rs\\.?", "").replaceAll("[^0-9.]", "");
        if (digits.isEmpty() || digits.equals(".")) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(digits);
            return value.signum() > 0 && value.precision() - value.scale() <= 8 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
