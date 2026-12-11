package com.manaforge.mobile.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import com.manaforge.engine.api.EngineTypes.BotLevel;
import com.manaforge.mobile.bench.Bench;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Runs the engine benchmark on the phone and shows it. Start it with
 * adb shell am start -n com.manaforge.mobile/com.manaforge.mobile.app.BenchActivity --ei games 3 --es level EXPERT
 * The report is also written to files/bench.json and logged under the tag ManaForgeBench.
 */
public final class BenchActivity extends Activity {

    private static final String TAG = "ManaForgeBench";

    private TextView output;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        output = new TextView(this);
        output.setTextIsSelectable(true);
        output.setPadding(32, 32, 32, 32);
        output.setTypeface(android.graphics.Typeface.MONOSPACE);
        output.setTextSize(12);
        scroll = new ScrollView(this);
        scroll.addView(output);
        setContentView(scroll);

        int games = getIntent().getIntExtra("games", 3);
        BotLevel level = BotLevel.valueOf(orDefault(getIntent().getStringExtra("level"), "MEDIUM"));
        new Thread(null, () -> run(games, level), "bench", 16L << 20).start();
    }

    private void run(int games, BotLevel level) {
        try {
            long began = System.nanoTime();
            File forgeDir = ForgeAssets.ensure(this, this::say);
            say("Extraction: " + (System.nanoTime() - began) / 1_000_000 + " ms");
            ActivityManager activities = getSystemService(ActivityManager.class);
            String machine = Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                    + " (API " + Build.VERSION.SDK_INT + "), " + Runtime.getRuntime().availableProcessors()
                    + " cores, " + Build.SUPPORTED_ABIS[0] + ", heap class " + activities.getMemoryClass()
                    + " MB, large heap " + activities.getLargeMemoryClass() + " MB";
            say(machine);
            Bench.Report report = Bench.run(forgeDir.getAbsolutePath(), machine, games, level, this::say);
            String json = Bench.json(report);
            Files.write(new File(getFilesDir(), "bench.json").toPath(), json.getBytes(StandardCharsets.UTF_8));
            say(json);
            Log.i(TAG, "BENCH_DONE");
        } catch (Throwable failure) {
            Log.e(TAG, "Benchmark failed", failure);
            say("FAILED: " + Log.getStackTraceString(failure));
            Log.i(TAG, "BENCH_FAILED");
        }
    }

    private void say(String line) {
        Log.i(TAG, line);
        runOnUiThread(() -> {
            output.append(line + "\n");
            scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
        });
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
