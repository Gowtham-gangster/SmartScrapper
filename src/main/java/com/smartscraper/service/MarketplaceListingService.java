package com.smartscraper.service;

import com.smartscraper.dto.ProductItem;
import com.smartscraper.dto.SearchResultDto;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Product pages on the large marketplaces. They don't allow an app to search
 * them, so their pages are found through web search and the sites themselves are
 * never contacted. That gives a title, a summary and a link, but no live price
 * or picture.
 */
@Service
public class MarketplaceListingService {

    private static final Map<String, String> STORES = new LinkedHashMap<>();

    static {
        STORES.put("amazon.in", "Amazon");
        STORES.put("flipkart.com", "Flipkart");
        STORES.put("myntra.com", "Myntra");
        STORES.put("meesho.com", "Meesho");
        STORES.put("ajio.com", "Ajio");
        STORES.put("croma.com", "Croma");
        STORES.put("reliancedigital.in", "Reliance Digital");
        STORES.put("jiomart.com", "JioMart");
        STORES.put("tatacliq.com", "Tata CLiQ");
        STORES.put("nykaa.com", "Nykaa");
        STORES.put("vijaysales.com", "Vijay Sales");
        STORES.put("ebay.com", "eBay");
    }

    private static final Pattern RUPEES = Pattern.compile("(?:₹|Rs\\.?\\s?)\\s?[0-9][0-9,]{2,}");
    private static final int PER_STORE = 8;

    private final WebSearchService webSearchService;

    public MarketplaceListingService(WebSearchService webSearchService) {
        this.webSearchService = webSearchService;
    }

    /** One list per marketplace that had a page about the query. */
    public Collection<List<ProductItem>> find(String query) {
        Map<String, List<ProductItem>> found = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (String search : List.of(query + " price amazon flipkart", query + " buy online myntra meesho ajio")) {
            for (SearchResultDto result : webSearchService.find(search).results()) {
                String store = store(result.getUrl());
                if (store == null || !seen.add(result.getUrl()) || result.getUrl().length() > 2048
                        || !WebSearchService.mentions(result.getTitle() + " " + result.getSnippet(), query)) {
                    continue;
                }
                List<ProductItem> items = found.computeIfAbsent(store, key -> new ArrayList<>());
                if (items.size() < PER_STORE) {
                    items.add(item(store, result));
                }
            }
        }
        return found.values();
    }

    public static boolean isMarketplace(String url) {
        return store(url) != null;
    }

    private static String store(String url) {
        try {
            String host = URI.create(url.replace(" ", "%20")).getHost();
            if (host == null) {
                return null;
            }
            return STORES.entrySet().stream()
                    .filter(entry -> host.equals(entry.getKey()) || host.endsWith("." + entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ProductItem item(String store, SearchResultDto result) {
        ProductItem product = new ProductItem();
        String name = result.getTitle();
        product.setName(name.length() > 500 ? name.substring(0, 500) : name);
        product.setUrl(result.getUrl());
        product.setSource(store);
        product.setCurrency("₹");
        // An amount quoted in a search summary may be old or for another variant,
        // so it is shown as a mention and never treated as the price.
        Matcher amount = RUPEES.matcher(result.getSnippet());
        String text = (amount.find() ? "Summary mentions " + amount.group() + ". " : "") + result.getSnippet();
        product.setDescription(text.length() > 600 ? text.substring(0, 599) + "…" : text);
        return product;
    }
}
