package com.smartscraper.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.smartscraper.dto.SearchResultDto;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/** Lays out a set of web search results, with their preview images, on A4 pages. */
@Service
public class SearchPdfService {

    private static final Color LINK = new Color(26, 79, 180);
    private static final Color GREY = new Color(100, 110, 106);

    private final LinkPreviewService previews;
    private final ExecutorService executor = Executors.newFixedThreadPool(6);

    public SearchPdfService(LinkPreviewService previews) {
        this.previews = previews;
    }

    private record Entry(SearchResultDto result, LinkPreviewService.Preview preview, byte[] image) {
    }

    public byte[] build(String query, List<SearchResultDto> results) throws InterruptedException {
        List<Callable<Entry>> tasks = new ArrayList<>();
        for (SearchResultDto result : results) {
            tasks.add(() -> {
                // Nothing to look up when the text and image are already known.
                LinkPreviewService.Preview preview = result.isKeepSnippet() && result.getImageUrl() != null
                        ? new LinkPreviewService.Preview(List.of(), "")
                        : previews.preview(result.getUrl());
                // Fall back to the image the search itself supplied (news feeds do).
                byte[] image = previews.image(preview.image());
                if (image == null && result.getImageUrl() != null) {
                    image = previews.image(result.getImageUrl());
                }
                return new Entry(result, preview, image);
            });
        }
        List<Future<Entry>> loaded = executor.invokeAll(tasks, 90, TimeUnit.SECONDS);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 40, 40, 44, 44);
        PdfWriter.getInstance(document, out);
        document.open();

        BaseFont regular = font("arial.ttf", BaseFont.HELVETICA);
        BaseFont bold = font("arialbd.ttf", BaseFont.HELVETICA_BOLD);
        document.add(new Paragraph("Search results: " + query, new Font(bold, 16)));
        Paragraph when = new Paragraph(results.size() + " results · "
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")),
                new Font(regular, 9, Font.NORMAL, GREY));
        when.setSpacingAfter(10);
        document.add(when);

        for (int i = 0; i < results.size(); i++) {
            Entry entry;
            try {
                entry = loaded.get(i).get();
            } catch (ExecutionException | CancellationException e) {
                // Too slow or unreachable: keep the result with its search snippet.
                entry = new Entry(results.get(i), new LinkPreviewService.Preview(List.of(), ""), null);
            }
            document.add(block(i + 1, entry, regular, bold));
        }
        document.close();
        return out.toByteArray();
    }

    private static PdfPTable block(int number, Entry entry, BaseFont regular, BaseFont bold) {
        SearchResultDto result = entry.result();
        PdfPCell text = cell();
        text.addElement(new Paragraph(number + ". " + result.getTitle(), new Font(bold, 12, Font.NORMAL, LINK)));
        List<String> paragraphs = result.isKeepSnippet() || entry.preview().paragraphs().isEmpty()
                ? List.of(result.getSnippet())
                : entry.preview().paragraphs();
        for (String paragraph : paragraphs) {
            Paragraph body = new Paragraph(13, paragraph, new Font(regular, 9.5f));
            body.setSpacingBefore(4);
            text.addElement(body);
        }
        Anchor link = new Anchor(result.getUrl(), new Font(regular, 8, Font.UNDERLINE, LINK));
        link.setReference(result.getUrl());
        Paragraph source = new Paragraph();
        source.setSpacingBefore(5);
        source.add(link);
        text.addElement(source);

        Image image = picture(entry.image());
        PdfPTable table = image == null ? new PdfPTable(1) : new PdfPTable(new float[]{72, 28});
        table.setWidthPercentage(100);
        table.setSpacingBefore(12);
        table.setKeepTogether(true);
        table.addCell(text);
        if (image != null) {
            image.scaleToFit(130, 100);
            PdfPCell side = cell();
            side.setHorizontalAlignment(Element.ALIGN_RIGHT);
            image.setAlignment(Element.ALIGN_RIGHT);
            side.addElement(image);
            table.addCell(side);
        }
        return table;
    }

    private static PdfPCell cell() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(new Color(210, 216, 214));
        cell.setPadding(6);
        cell.setPaddingBottom(10);
        return cell;
    }

    /** Null for a missing image or a format PDF can't embed (such as WebP or SVG). */
    private static Image picture(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            return Image.getInstance(shrink(bytes));
        } catch (Exception e) {
            return null;
        }
    }

    /** Redraws large pictures at thumbnail size, so the PDF stays small. */
    private static byte[] shrink(byte[] bytes) throws IOException {
        BufferedImage original = ImageIO.read(new ByteArrayInputStream(bytes));
        if (original == null || Math.max(original.getWidth(), original.getHeight()) <= 420) {
            return bytes;
        }
        double scale = 420.0 / Math.max(original.getWidth(), original.getHeight());
        int width = Math.max(1, (int) (original.getWidth() * scale));
        int height = Math.max(1, (int) (original.getHeight() * scale));
        BufferedImage small = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = small.createGraphics();
        // JPEG has no transparency, so see-through areas become white.
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.drawImage(original.getScaledInstance(width, height, java.awt.Image.SCALE_SMOOTH), 0, 0, null);
        graphics.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(small, "jpg", out);
        return out.toByteArray();
    }

    /** A system TrueType font covers far more characters than the built-in PDF fonts. */
    private static BaseFont font(String windowsName, String fallback) {
        try {
            File file = new File("C:/Windows/Fonts/" + windowsName);
            return file.exists()
                    ? BaseFont.createFont(file.getPath(), BaseFont.IDENTITY_H, BaseFont.EMBEDDED)
                    : BaseFont.createFont(fallback, BaseFont.CP1252, BaseFont.NOT_EMBEDDED);
        } catch (Exception e) {
            throw new IllegalStateException("No usable PDF font", e);
        }
    }
}
