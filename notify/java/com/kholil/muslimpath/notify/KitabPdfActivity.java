package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * In-app PDF reader for downloaded Kitab books (v3.1).
 *
 * The owner ruled that a downloaded book must open INSIDE the app —
 * never in an external viewer app or a browser. This activity renders
 * the local PDF with Android's built-in PdfRenderer, fully offline:
 * a simple page view with আগের/পরের পৃষ্ঠা buttons and a page counter.
 * It is launched by AppUpdatePlugin.kitabOpenInApp with the absolute
 * file path in the "path" extra and the book title in "title".
 */
public class KitabPdfActivity extends Activity {

    private ParcelFileDescriptor fd;
    private PdfRenderer renderer;
    private PdfRenderer.Page currentPage;
    private ImageView pageView;
    private TextView pageLabel;
    private Button prevBtn, nextBtn;
    private int pageIndex = 0;
    private int pageCount = 0;
    private int renderToken = 0;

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

        String path = getIntent().getStringExtra("path");
        String title = getIntent().getStringExtra("title");
        if (title == null || title.trim().isEmpty()) title = "কিতাব";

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
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        top.addView(titleView, tlp);

        pageLabel = new TextView(this);
        pageLabel.setTextColor(Color.rgb(200, 200, 200));
        pageLabel.setTextSize(13);
        top.addView(pageLabel);
        root.addView(top);

        ScrollView scroll = new ScrollView(this);
        pageView = new ImageView(this);
        pageView.setAdjustViewBounds(true);
        pageView.setBackgroundColor(Color.WHITE);
        scroll.addView(pageView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(8, 8, 8, 8);
        bottom.setBackgroundColor(Color.rgb(27, 27, 27));
        prevBtn = new Button(this);
        prevBtn.setText("← আগের পৃষ্ঠা");
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPage(pageIndex - 1); }
        });
        nextBtn = new Button(this);
        nextBtn.setText("পরের পৃষ্ঠা →");
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPage(pageIndex + 1); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bottom.addView(prevBtn, blp);
        bottom.addView(nextBtn, blp);
        root.addView(bottom);

        setContentView(root);

        try {
            if (path == null) throw new Exception("no path");
            File f = new File(path);
            if (!f.exists()) throw new Exception("not found");
            fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(fd);
            pageCount = renderer.getPageCount();
            if (pageCount <= 0) throw new Exception("empty");
            showPage(0);
        } catch (Exception e) {
            Toast.makeText(this, "পিডিএফ খোলা যায়নি", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void showPage(final int idx) {
        if (renderer == null || idx < 0 || idx >= pageCount) return;
        pageIndex = idx;
        final int token = ++renderToken;
        prevBtn.setEnabled(idx > 0);
        nextBtn.setEnabled(idx < pageCount - 1);
        pageLabel.setText("পৃষ্ঠা " + bn(idx + 1) + " / " + bn(pageCount));
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    synchronized (KitabPdfActivity.this) {
                        if (currentPage != null) { currentPage.close(); currentPage = null; }
                        PdfRenderer.Page page = renderer.openPage(idx);
                        currentPage = page;
                        int targetW = Math.min(1600,
                                getResources().getDisplayMetrics().widthPixels * 2);
                        if (targetW <= 0) targetW = 1200;
                        int w = targetW;
                        int h = Math.max(1, (int) ((long) page.getHeight() * w / page.getWidth()));
                        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(Color.WHITE);
                        page.render(bmp, null, null,
                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    }
                } catch (Exception ignored) {
                    bmp = null;
                }
                final Bitmap out = bmp;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (token != renderToken) return;
                        if (out != null) pageView.setImageBitmap(out);
                        else Toast.makeText(KitabPdfActivity.this,
                                "পৃষ্ঠা লোড করা যায়নি", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { if (currentPage != null) currentPage.close(); } catch (Exception ignored) {}
        try { if (renderer != null) renderer.close(); } catch (Exception ignored) {}
        try { if (fd != null) fd.close(); } catch (Exception ignored) {}
    }
}
