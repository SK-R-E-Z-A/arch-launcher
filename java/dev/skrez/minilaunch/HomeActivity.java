package dev.skrez.minilaunch;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * A deliberately small launcher for the Galaxy A03s.
 *
 * Framework classes only - no AndroidX, no Compose, no image library. The three
 * things that make it cheap on this phone:
 *   1. No AppWidgetHost at all (the phone has zero widgets placed), which also
 *      avoids enumerating the ~101 installed widget providers.
 *   2. windowShowWallpaper=false, so no wallpaper texture is composited.
 *   3. Icons rasterised once at exactly the grid size and cached as bitmaps,
 *      rather than re-compositing adaptive icons on every draw.
 */
public class HomeActivity extends Activity {

    private static final int COLS = 4;
    private static final int ICON_DP = 52;

    private final List<AppEntry> all = new ArrayList<>();
    private final List<AppEntry> shown = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** Icons waiting to be rasterised. Visible cells are pushed to the front. */
    private final LinkedBlockingDeque<IconRequest> iconQueue = new LinkedBlockingDeque<>();

    private LruCache<String, Bitmap> icons;
    private AppAdapter adapter;
    private GridView grid;
    private EditText filter;
    private TextView status;
    private int iconPx;
    private BroadcastReceiver pkgReceiver;
    private volatile boolean loading;

    static final class AppEntry {
        final String pkg;
        final String cls;
        final String label;
        final String lower;

        AppEntry(String pkg, String cls, String label) {
            this.pkg = pkg;
            this.cls = cls;
            this.label = label;
            this.lower = label.toLowerCase(Locale.ROOT);
        }

        String key() {
            return pkg + "/" + cls;
        }
    }

    /** One pending icon rasterisation, plus the cell that asked for it. */
    static final class IconRequest {
        final AppEntry entry;
        final ImageView target;

        IconRequest(AppEntry entry, ImageView target) {
            this.entry = entry;
            this.target = target;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        iconPx = (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, ICON_DP, getResources().getDisplayMetrics());

        // Cache sized to the real cost: iconPx^2 * 4 bytes per entry.
        int perIcon = Math.max(1, iconPx * iconPx * 4);
        int cacheBytes = 6 * 1024 * 1024;
        icons = new LruCache<String, Bitmap>(Math.max(32, cacheBytes / perIcon)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return 1;
            }
        };

        setContentView(buildUi());
        startIconWorker();
        reload();
    }

    /**
     * Single background thread that turns Drawables into Bitmaps on demand.
     * Runs below normal priority so it can never steal a frame from scrolling.
     */
    private void startIconWorker() {
        Thread t = new Thread(() -> {
            PackageManager pm = getPackageManager();
            while (true) {
                IconRequest req;
                try {
                    req = iconQueue.takeFirst();
                } catch (InterruptedException ie) {
                    return;
                }
                Bitmap bm = icons.get(req.entry.key());
                if (bm == null) {
                    try {
                        ComponentName cn = new ComponentName(req.entry.pkg, req.entry.cls);
                        bm = rasterise(pm.getActivityIcon(cn));
                        icons.put(req.entry.key(), bm);
                    } catch (Throwable ignored) {
                        continue; // a broken icon must not kill the worker
                    }
                }
                final Bitmap done = bm;
                final ImageView iv = req.target;
                final String key = req.entry.key();
                ui.post(() -> {
                    // The cell may have been recycled onto a different app.
                    if (key.equals(iv.getTag())) iv.setImageBitmap(done);
                });
            }
        }, "minilaunch-icons");
        t.setPriority(Thread.MIN_PRIORITY + 1);
        t.setDaemon(true);
        t.start();
    }

    private View buildUi() {
        int pad = dp(10);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.home_bg));
        root.setPadding(pad, dp(28), pad, 0);
        root.setFitsSystemWindows(true);
        // Takes initial focus so the search box does not grab it on launch.
        // A focused EditText blinks its cursor twice a second forever, which
        // means the home screen never actually goes idle.
        root.setFocusableInTouchMode(true);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        filter = new EditText(this);
        filter.setHint("Search apps");
        filter.setSingleLine(true);
        filter.setInputType(InputType.TYPE_CLASS_TEXT);
        filter.setTextColor(getColor(R.color.home_text));
        filter.setHintTextColor(getColor(R.color.home_dim));
        filter.setBackgroundColor(0x00000000);
        filter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        filter.setCursorVisible(false);
        filter.setOnFocusChangeListener((v, has) -> filter.setCursorVisible(has));
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        bar.addView(filter, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView swap = new TextView(this);
        swap.setText("Switch");
        swap.setTextColor(getColor(R.color.home_accent));
        swap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        swap.setPadding(pad, pad, pad, pad);
        swap.setOnClickListener(v -> openHomePicker(this));
        bar.addView(swap);

        root.addView(bar);

        status = new TextView(this);
        status.setTextColor(getColor(R.color.home_dim));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setPadding(pad, 0, pad, pad);
        status.setText("Loading apps\u2026");
        root.addView(status);

        grid = new GridView(this);
        grid.setNumColumns(COLS);
        grid.setVerticalSpacing(dp(14));
        grid.setPadding(0, dp(4), 0, dp(8));
        grid.setClipToPadding(false);
        grid.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

        // Scrolling cost, in order of how much each one matters here:
        //  - scrolling/animation caches allocate a bitmap per child during a
        //    fling. On a 3.8 GB phone that is the main source of jank.
        //  - the overscroll glow is a whole extra textured draw pass at both
        //    ends of the list.
        //  - drawSelectorOnTop forces the selector over every child; under it
        //    is fine and costs one less pass.
        //  - a smooth scrollbar measures children to size the thumb; the
        //    cheap one counts rows instead.
        grid.setScrollingCacheEnabled(false);
        grid.setAnimationCacheEnabled(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setDrawSelectorOnTop(false);
        grid.setSmoothScrollbarEnabled(false);
        adapter = new AppAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((AdapterView<?> p, View v, int pos, long id) -> launch(pos, v));
        grid.setOnItemLongClickListener((AdapterView<?> p, View v, int pos, long id) -> {
            appInfo(pos);
            return true;
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /** Loads the app list and rasterises every icon off the main thread. */
    private void reload() {
        if (loading) return;
        loading = true;

        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent probe = new Intent(Intent.ACTION_MAIN, null);
            probe.addCategory(Intent.CATEGORY_LAUNCHER);

            List<ResolveInfo> found = pm.queryIntentActivities(probe, 0);
            List<AppEntry> built = new ArrayList<>(found.size());
            String self = getPackageName();

            for (ResolveInfo ri : found) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (self.equals(pkg)) continue; // don't list ourselves
                CharSequence lbl = ri.loadLabel(pm);
                String label = lbl == null ? pkg : lbl.toString();
                // Labels only. Icons are rasterised lazily, per visible cell,
                // by the icon worker - loading all 76 up front cost ~144 MB
                // for two seconds and bought nothing.
                built.add(new AppEntry(pkg, ri.activityInfo.name, label));
            }

            Collections.sort(built, new Comparator<AppEntry>() {
                @Override
                public int compare(AppEntry a, AppEntry b) {
                    return a.lower.compareTo(b.lower);
                }
            });

            ui.post(() -> {
                all.clear();
                all.addAll(built);
                applyFilter(filter == null ? "" : filter.getText().toString());
                status.setText(all.size() + " apps");
                loading = false;
            });
        }, "minilaunch-load").start();
    }

    private Bitmap rasterise(Drawable d) {
        if (d instanceof BitmapDrawable) {
            Bitmap src = ((BitmapDrawable) d).getBitmap();
            if (src != null && src.getWidth() == iconPx && src.getHeight() == iconPx) {
                return src;
            }
        }
        Bitmap bm = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        d.setBounds(0, 0, iconPx, iconPx);
        d.draw(c);
        return bm;
    }

    private void applyFilter(String q) {
        String needle = q.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        if (needle.isEmpty()) {
            shown.addAll(all);
        } else {
            for (AppEntry e : all) {
                if (e.lower.contains(needle)) shown.add(e);
            }
        }
        adapter.notifyDataSetChanged();
        if (status != null && !loading) {
            status.setText(needle.isEmpty()
                    ? all.size() + " apps"
                    : shown.size() + " of " + all.size());
        }
    }

    private void launch(int pos, View from) {
        if (pos < 0 || pos >= shown.size()) return;
        AppEntry e = shown.get(pos);
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setComponent(new ComponentName(e.pkg, e.cls));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

        // Zoom the new window out of the icon that was tapped. The system
        // composites this on the render thread, so it costs us nothing and
        // covers the cold-start wait with motion instead of a blank frame.
        Bundle opts = null;
        try {
            if (from != null) {
                opts = ActivityOptions.makeScaleUpAnimation(
                        from, 0, 0, from.getWidth(), from.getHeight()).toBundle();
            }
        } catch (Throwable ignored) {
        }

        try {
            startActivity(i, opts);
        } catch (Throwable t) {
            Toast.makeText(this, "Could not open " + e.label, Toast.LENGTH_SHORT).show();
        }
    }

    private void appInfo(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        AppEntry e = shown.get(pos);
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + e.pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Opens the system Home-app picker. Samsung does not always ship
     * HOME_SETTINGS, so fall back through the default-apps screens.
     */
    static void openHomePicker(Context ctx) {
        String[] actions = {
                "android.settings.HOME_SETTINGS",
                android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                android.provider.Settings.ACTION_SETTINGS
        };
        for (String a : actions) {
            Intent i = new Intent(a);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(ctx.getPackageManager()) != null) {
                try {
                    ctx.startActivity(i);
                    return;
                } catch (Throwable ignored) {
                }
            }
        }
        Toast.makeText(ctx, "Open Settings > Apps > Default apps > Home app",
                Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pkgReceiver == null) {
            pkgReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    reload();
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_PACKAGE_ADDED);
            f.addAction(Intent.ACTION_PACKAGE_REMOVED);
            f.addAction(Intent.ACTION_PACKAGE_CHANGED);
            f.addAction(Intent.ACTION_PACKAGE_REPLACED);
            f.addDataScheme("package");
            registerReceiver(pkgReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (pkgReceiver != null) {
            try {
                unregisterReceiver(pkgReceiver);
            } catch (Throwable ignored) {
            }
            pkgReceiver = null;
        }
    }

    /** Pressing Home while already home: reset to a clean state. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (filter != null) {
            filter.setText("");
            filter.clearFocus();
        }
        if (grid != null) grid.setSelection(0);
    }

    /** A launcher must not finish on Back. */
    @Override
    public void onBackPressed() {
        // intentionally empty
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int p) { return shown.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout cell;
            ImageView iv;
            TextView tv;

            if (convertView instanceof LinearLayout) {
                cell = (LinearLayout) convertView;
                iv = (ImageView) cell.getChildAt(0);
                tv = (TextView) cell.getChildAt(1);
            } else {
                cell = new LinearLayout(HomeActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(0, dp(6), 0, dp(6));

                iv = new ImageView(HomeActivity.this);
                cell.addView(iv, new LinearLayout.LayoutParams(iconPx, iconPx));

                tv = new TextView(HomeActivity.this);
                tv.setTextColor(getColor(R.color.home_text));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                tv.setPadding(dp(2), dp(4), dp(2), 0);
                cell.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            AppEntry e = shown.get(pos);
            String key = e.key();
            tv.setText(e.label);
            iv.setTag(key);

            Bitmap bm = icons.get(key);
            if (bm != null) {
                iv.setImageBitmap(bm);
            } else {
                // Clear first so a recycled cell never shows the wrong icon,
                // then ask the worker. Front of the queue: this cell is on
                // screen right now, anything still queued behind it is not.
                iv.setImageBitmap(null);
                iconQueue.offerFirst(new IconRequest(e, iv));
                // A long fling can queue the same cell many times; the stale
                // tail is all off-screen by now, so drop it.
                while (iconQueue.size() > 48) iconQueue.pollLast();
            }
            return cell;
        }
    }
}
