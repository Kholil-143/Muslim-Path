package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app PDF reader for downloaded Kitab books (v3.2).
 *
 * The owner ruled that a downloaded book must open INSIDE the app —
 * never in an external viewer app or a browser — and (v3.2) that it
 * must read like a normal PDF viewer: pages stacked vertically in one
 * continuous scroll, with NO prev/next page buttons at all. This activity
 * renders the local PDF with Android's built-in PdfRenderer, fully
 * offline. Pages are rendered lazily as they approach the viewport and
 * their bitmaps are recycled once they scroll away, so books with
 * hundreds of pages do not exhaust memory. A small page indicator in
 * the top bar ("পৃষ্ঠা ৩ / ২৫০") is the only chrome besides the title.
 * It is launched by AppUpdatePlugin.kitabOpenInApp with the absolute
 * file path in the "path" extra and the book title in "title".
 */
public class KitabPdfActivity extends Activity {

    private ParcelFileDescriptor fd;
    private PdfRenderer renderer;
    private final Object pdfLock = new Object();
    private ExecutorService renderExec;

    private ScrollView scroll;
    private LinearLayout stack;
    private TextView pageLabel;
    private TextView loadingView;

    private int pageCount = 0;
    private int[] pageW;      // page width in PDF points
    private int[] pageH;      // page height in PDF points
    private int[] dispH;      // display height in px at the view width
    private int[] tops;       // cumulative top offset of each page in px
    private ImageView[] slots;
    private Bitmap[] bitmaps;
    private boolean[] queued;
    private int viewWidth = 0;
    private int gapPx = 0;
    private volatile boolean destroyed = false;

    private static final int MAX_RENDER_W = 1440;
    private static final int PREFETCH = 1;   // render this many pages beyond the visible ones
    private static final int KEEP = 2;       // keep bitmaps this many pages beyond the visible ones

    private static String bn(int n) {
        String s = String.valueOf(n);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '0' && c <= '9' ? (char) ('০' + (c - '0')) : c);
        }
        return b.toString();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        final String path = getIntent().getStringExtra("path");
        String title = getIntent().getStringExtra("title");
        if (title == null || title.trim().isEmpty()) title = "কিতাব";

        gapPx = Math.round(10 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(17, 17, 17));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(8, 8, 8, 8);
        top.setBackgroundColor(Color.rgb(27, 27, 27));

        Button back = new Button(this);
        back.setText("← ফিরে যান");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(back);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(15);
        titleView.setPadding(12, 0, 8, 0);
        top.addView(titleView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        pageLabel = new TextView(this);
        pageLabel.setTextColor(Color.rgb(200, 200, 200));
        pageLabel.setTextSize(13);
        top.addView(pageLabel);
        root.addView(top);

        FrameLayout body = new FrameLayout(this);
        scroll = new ScrollView(this);
        stack = new LinearLayout(this);
        stack.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(stack, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        body.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        loadingView = new TextView(this);
        loadingView.setText("লোড হচ্ছে…");
        loadingView.setTextColor(Color.rgb(220, 220, 220));
        loadingView.setTextSize(16);
        loadingView.setGravity(Gravity.CENTER);
        body.addView(loadingView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        renderExec = Executors.newSingleThreadExecutor();
        renderExec.execute(new Runnable() {
            @Override public void run() { openBook(path); }
        });
    }

    /** Opens the PDF and reads every page's size (background thread). */
    private void openBook(String path) {
        try {
            if (path == null) throw new Exception("no path");
            File f = new File(path);
            if (!f.exists()) throw new Exception("not found");
            ParcelFileDescriptor nfd = ParcelFileDescriptor.open(
                    f, ParcelFileDescriptor.MODE_READ_ONLY);
            PdfRenderer nr;
            synchronized (pdfLock) {
                fd = nfd;
                renderer = new PdfRenderer(fd);
                nr = renderer;
                pageCount = renderer.getPageCount();
                if (pageCount <= 0) throw new Exception("empty");
                pageW = new int[pageCount];
                pageH = new int[pageCount];
                for (int i = 0; i < pageCount; i++) {
                    PdfRenderer.Page p = nr.openPage(i);
                    pageW[i] = p.getWidth();
                    pageH[i] = p.getHeight();
                    p.close();
                }
            }
        } catch (Exception e) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (destroyed) return;
                    Toast.makeText(KitabPdfActivity.this,
                            "পিডিএফ খোলা যায়নি", Toast.LENGTH_LONG).show();
                    finish();
                }
            });
            return;
        }
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (!destroyed) buildPages();
            }
        });
    }

    /** Builds one placeholder slot per page at its true aspect height. */
    private void buildPages() {
        viewWidth = scroll.getWidth();
        if (viewWidth <= 0) viewWidth = getResources().getDisplayMetrics().widthPixels;
        dispH = new int[pageCount];
        tops = new int[pageCount];
        slots = new ImageView[pageCount];
        bitmaps = new Bitmap[pageCount];
        queued = new boolean[pageCount];
        int y = 0;
        for (int i = 0; i < pageCount; i++) {
            int h = Math.max(1, (int) Math.round(
                    (double) viewWidth * pageH[i] / pageW[i]));
            dispH[i] = h;
            tops[i] = y;
            y += h + gapPx;

            FrameLayout holder = new FrameLayout(this);
            holder.setBackgroundColor(Color.WHITE);
            TextView num = new TextView(this);
            num.setText(bn(i + 1));
            num.setTextColor(Color.rgb(150, 150, 150));
            num.setTextSize(20);
            num.setGravity(Gravity.CENTER);
            holder.addView(num, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            holder.addView(iv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            slots[i] = iv;

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, h);
            if (i > 0) lp.topMargin = gapPx;
            stack.addView(holder, lp);
        }
        loadingView.setVisibility(View.GONE);
        pageLabel.setText("পৃষ্ঠা " + bn(1) + " / " + bn(pageCount));
        scroll.getViewTreeObserver().addOnScrollChangedListener(
                new ViewTreeObserver.OnScrollChangedListener() {
                    @Override public void onScrollChanged() { updateWindow(); }
                });
        scroll.post(new Runnable() {
            @Override public void run() { updateWindow(); }
        });
    }

    /** Index of the page containing content offset y (binary search). */
    private int pageAt(int y) {
        int lo = 0, hi = pageCount - 1, ans = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (tops[mid] <= y) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans;
    }

    /**
     * Works out which pages are visible, queues renders for them (plus a
     * small prefetch margin), recycles bitmaps that scrolled far away and
     * refreshes the page indicator. Runs on the UI thread.
     */
    private void updateWindow() {
        if (destroyed || pageCount == 0 || slots == null) return;
        int y0 = scroll.getScrollY();
        int vh = scroll.getHeight();
        int first = pageAt(y0);
        int last = pageAt(y0 + Math.max(0, vh - 1));
        int current = pageAt(y0 + vh / 2);
        pageLabel.setText("পৃষ্ঠা " + bn(current + 1) + " / " + bn(pageCount));

        int wantFrom = Math.max(0, first - PREFETCH);
        int wantTo = Math.min(pageCount - 1, last + PREFETCH);
        for (int i = wantFrom; i <= wantTo; i++) {
            if (bitmaps[i] == null && !queued[i]) queueRender(i);
        }
        int keepFrom = Math.max(0, first - KEEP);
        int keepTo = Math.min(pageCount - 1, last + KEEP);
        for (int i = 0; i < pageCount; i++) {
            if (bitmaps[i] != null && (i < keepFrom || i > keepTo)) {
                slots[i].setImageBitmap(null);
                bitmaps[i].recycle();
                bitmaps[i] = null;
            }
        }
    }

    private void queueRender(final int idx) {
        queued[idx] = true;
        renderExec.execute(new Runnable() {
            @Override public void run() {
                Bitmap bmp = renderPage(idx, MAX_RENDER_W);
                if (bmp == null) bmp = renderPage(idx, 1000); // OOM retry, smaller
                final Bitmap out = bmp;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        queued[idx] = false;
                        if (destroyed) {
                            if (out != null) out.recycle();
                            return;
                        }
                        if (out == null) return;
                        if (bitmaps[idx] != null) { out.recycle(); return; }
                        bitmaps[idx] = out;
                        slots[idx].setImageBitmap(out);
                        updateWindow(); // evict at once if it is already out of range
                    }
                });
            }
        });
    }

    /** Renders one page on the render thread; null on any failure. */
    private Bitmap renderPage(int idx, int maxW) {
        synchronized (pdfLock) {
            if (destroyed || renderer == null) return null;
            PdfRenderer.Page page = null;
            try {
                page = renderer.openPage(idx);
                int targetW = Math.min(maxW,
                        getResources().getDisplayMetrics().widthPixels * 2);
                if (targetW <= 0) targetW = 1200;
                int w = targetW;
                int h = Math.max(1, (int) ((long) page.getHeight() * w / page.getWidth()));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null,
                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return bmp;
            } catch (Exception e) {
                return null;
            } catch (OutOfMemoryError e) {
                return null;
            } finally {
                if (page != null) {
                    try { page.close(); } catch (Exception ignored) {}
                }
            }
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
        if (renderExec != null) renderExec.shutdownNow();
        if (bitmaps != null) {
            for (int i = 0; i < bitmaps.length; i++) {
                if (bitmaps[i] != null) {
                    try { bitmaps[i].recycle(); } catch (Exception ignored) {}
                    bitmaps[i] = null;
                }
            }
        }
        synchronized (pdfLock) {
            try { if (renderer != null) renderer.close(); } catch (Exception ignored) {}
            try { if (fd != null) fd.close(); } catch (Exception ignored) {}
            renderer = null;
            fd = null;
        }
    }
}
