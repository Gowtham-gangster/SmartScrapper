# SmartScraper

One search desk for the web, news, research papers and product prices. Search, save what matters and download it as a PDF. No account and no database.

Built with Java, Spring Boot and Thymeleaf.

## Contents

- [About](#about)
- [What it does](#what-it-does)
- [Tech stack](#tech-stack)
- [Architecture](#architecture)
- [Your data stays in your browser](#your-data-stays-in-your-browser)
- [Run it locally](#run-it-locally)
- [Settings](#settings)
- [Deploy](#deploy)
- [Project layout](#project-layout)
- [Good to know](#good-to-know)
- [Contributing](#contributing)
- [Feedback](#feedback)
- [Author](#author)

## About

Looking something up often means jumping between a search engine, news sites, a paper index and several shops, then losing track of what you found. SmartScraper puts those four searches behind one menu. You can keep the results worth keeping and take them away as a PDF.

It collects public pages, feeds and open APIs at the moment you search. It does not build or store an index of its own. Before reading a result page for a preview, it checks the site's `robots.txt`.

## What it does

| Tool | What you get | Where results come from |
|---|---|---|
| **Web** | Merged results, suggestions, page previews and a topic summary | DuckDuckGo, Wikipedia, Bing News, Marginalia, Hacker News |
| **News** | Newest articles first, with source and date | RSS feeds: Bing News, BBC, The Hindu, Times of India, NDTV, TechCrunch |
| **Research** | Year filters, "cited by" lists, APA, MLA and BibTeX citations, CSV export | OpenAlex, with Crossref as a fallback |
| **Products** | List or grid view, with price, store, brand and rating filters | Snapdeal, Poorvika, MD Computers, Prime ABGB, boAt, Headphone Zone |

Product results can also include pages from larger marketplaces such as Amazon and Flipkart. These are found through web search only; the app does not contact those sites for them.

Every tool can export to an A4 PDF.

## Tech stack

| Area | Used |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2 (Spring Web, Actuator) |
| Pages | Thymeleaf, plain CSS and JavaScript, no front-end framework |
| Fetching and parsing | Jsoup |
| PDF | OpenPDF |
| Storage | The browser's local storage; no database |
| Build and run | Maven, Docker |
| Fonts | Fraunces and Instrument Sans, from Google Fonts |

Earlier versions used a Node.js Puppeteer service for pages that need a browser. It was removed because the current sources don't need it.

## Architecture

```mermaid
flowchart LR
    subgraph Browser
        UI[Pages and scripts]
        LS[(Local storage)]
        UI <--> LS
    end

    subgraph Server[Spring Boot app]
        PC[PageController]
        SV[Search services]
        PV[Link previews]
        PDF[PDF builder]
        PC --> SV
        PC --> PV
        PC --> PDF
        PDF --> PV
    end

    subgraph Outside[Outside sources]
        WEB[Search engines, feeds and APIs]
        SHOP[Stores]
        PAGES[Result pages]
    end

    UI -->|search, preview, export| PC
    SV --> WEB
    SV --> SHOP
    PV --> PAGES
```

**How a search works**

1. The browser asks for a results page, such as `/search?q=solar`.
2. `PageController` calls the service for that tool, which reads its sources and merges the results.
3. The server renders the page and keeps the results in memory for about ten minutes.
4. The browser then requests longer text and pictures for the results.
5. Save and History write to local storage. Export asks the server to build the PDF.

The server has no database and no user sessions, so any copy of it can answer any request.

**Main routes**

| Route | Purpose |
|---|---|
| `/` and `/dashboard` | Landing page and home |
| `/search`, `/news/results`, `/research/results`, `/ecommerce/results` | Results, with `?q=` |
| `/saved`, `/history`, `/exports` | Pages filled from local storage |
| `POST /export/web`, `/export/research`, `/export/pdf` | Build a PDF |

## Your data stays in your browser

The landing page has one button that opens the dashboard under a random name. Your name, search history, saved items and list of exports are kept in the browser's local storage. The server stores none of it.

- Clearing browser data, or using another device, starts fresh.
- Opening a search from History runs it again, so results may differ.
- Downloading an old export builds the file again.

## Run it locally

You need Java 17 or newer and Maven.

```bash
git clone https://github.com/Gowtham-gangster/SmartScrapper.git
cd SmartScrapper
mvn clean package
java -jar target/SmartScraper-1.0.0.jar
```

Then open http://localhost:7504.

### With Docker

```bash
docker compose up --build
```

## Settings

All are optional environment variables.

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | `7504` | Port the app listens on (the Docker image sets `8080`) |
| `OPENALEX_API_KEY` | none | Your own OpenAlex key, for a higher research search allowance |

A health check is available at `/actuator/health`.

## Deploy

The repository includes `Dockerfile.vercel` for Vercel's container support, which is in beta.

1. Import the repository in Vercel.
2. Check that the preset is **Container** and the root directory is `./`.
3. Add the environment variable `PORT` = `8080`.
4. Deploy.

The `Dockerfile` can be used on other hosts that run containers.

## Project layout

```
src/main/java/com/smartscraper/
  web/         pages, searches and PDF export
  service/     one class per search source or job
  dto/ entity/ result objects
  exception/   error pages
src/main/resources/
  templates/   Thymeleaf pages
  static/      styles, scripts and the icon
```

In the browser, `static/js/store.js` handles everything that is saved.

## Good to know

- Search sources can limit or block requests, especially from hosting providers. A source that does not answer is skipped.
- A full web search PDF reads every result page, so it can take a minute or more.
- Very large PDFs may exceed a host's response size limit.
- There are no accounts, so anyone who can open a deployed copy can search with it.
- Prices change. Check the store page before buying.
- Some sources have their own terms. Marginalia's public API, for example, is for non-commercial use.

### Windows: "Unable to establish loopback connection"

If Java stops with this error, point it at another temporary folder before running:

```powershell
$env:JAVA_TOOL_OPTIONS="-Djdk.net.unixdomain.tmpdir=C:/Users/Public"
```

## Contributing

Contributions are welcome.

1. Fork the repository.
2. Create a branch: `git checkout -b feature/short-name`.
3. Make your change and check it with `mvn clean package`.
4. Commit, push and open a pull request that says what changed and why.

When adding a search source, respect its terms and `robots.txt`, and do not work around blocks or CAPTCHAs.

## Feedback

Found a bug or have an idea? [Open an issue](https://github.com/Gowtham-gangster/SmartScrapper/issues). For a bug, say what you searched for, what you expected and what happened.

## Author

Built by [Gowtham](https://github.com/Gowtham-gangster).
