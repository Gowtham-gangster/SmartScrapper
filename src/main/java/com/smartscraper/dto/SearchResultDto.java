package com.smartscraper.dto;

public class SearchResultDto {
    private String title;
    private String snippet;
    private String url;
    private String displayUrl;

    private String source;
    private boolean keepSnippet;

    /** True when the snippet is better than page text (a paper's abstract). */
    public boolean isKeepSnippet() {
        return keepSnippet;
    }

    public void setKeepSnippet(boolean keepSnippet) {
        this.keepSnippet = keepSnippet;
    }
    private String imageUrl;

    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String imageUrl) {
        this.imageUrl = imageUrl;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSnippet() {
        return snippet;
    }

    public void setSnippet(String snippet) {
        this.snippet = snippet;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getDisplayUrl() {
        return displayUrl;
    }

    public void setDisplayUrl(String displayUrl) {
        this.displayUrl = displayUrl;
    }
}

