package dev.selkie.armv7spike;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.io.*;

/** Throwaway (droidc-dev/Selkie#329): runs assets/run.sh in the app's sandbox and logs its output. */
public class Main extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("Selkie armv7 spike running. Output goes to logcat.");
        setContentView(view);
        new Thread(() -> {
            try { System.loadLibrary("selkie_compositor"); Log.i("SPIKE", "compositor library loaded"); }
            catch (Throwable e) { Log.i("SPIKE", "compositor load failed: " + e); }
            try {
                File files = getFilesDir();
                for (String name : getAssets().list("spike")) {
                    try (InputStream in = getAssets().open("spike/" + name);
                         OutputStream out = new FileOutputStream(new File(files, name))) {
                        byte[] buf = new byte[65536];
                        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    }
                }
                ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", new File(files, "run.sh").getPath());
                pb.redirectErrorStream(true);
                pb.environment().put("FILES", files.getPath());
                pb.environment().put("NATIVE", getApplicationInfo().nativeLibraryDir);
                Process p = pb.start();
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                for (String line; (line = r.readLine()) != null; ) Log.i("SPIKE", line);
                Log.i("SPIKE", "DONE exit=" + p.waitFor());
            } catch (Exception e) {
                Log.e("SPIKE", "FAILED", e);
            }
        }).start();
    }
}
