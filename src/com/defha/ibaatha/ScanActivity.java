package com.defha.ibaatha;

import android.app.Activity;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.util.List;

/** Camera QR scanner (ZXing core, Apache-2.0). Returns "result" extra. */
public class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private Camera camera;
    private SurfaceView preview;
    private final MultiFormatReader reader = new MultiFormatReader();
    private volatile boolean decoding = false;
    private volatile boolean done = false;
    private int previewWidth, previewHeight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        preview = new SurfaceView(this);
        preview.getHolder().addCallback(this);
        root.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        TextView hint = Ui.text(this,
                I18n.arabic ? "وجّه الكاميرا لرمز QR في هاتف المستقبِل" : "Point the camera at the receiver's QR code",
                17, 0xFFFFFFFF, true);
        hint.setGravity(Gravity.CENTER);
        hint.setBackground(Ui.round(0xAA000000, 16, this));
        hint.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = Ui.dp(this, 40);
        root.addView(hint, lp);
        setContentView(root);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        try {
            camera = Camera.open();
            Camera.Parameters params = camera.getParameters();
            List<Camera.Size> sizes = params.getSupportedPreviewSizes();
            Camera.Size best = sizes.get(0);
            for (Camera.Size s : sizes) {
                if (s.width >= 1280 && s.width < best.width || best.width < 1280 && s.width > best.width) {
                    if (s.width <= 1920) best = s;
                }
            }
            params.setPreviewSize(best.width, best.height);
            previewWidth = best.width;
            previewHeight = best.height;
            List<String> focusModes = params.getSupportedFocusModes();
            if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(params);
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(holder);
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        releaseCamera();
    }

    @Override
    public void onPreviewFrame(final byte[] data, Camera cam) {
        if (done || decoding || data == null) return;
        decoding = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    // preview is rotated 90° for display; rotate the Y plane back
                    byte[] rotated = rotateY(data, previewWidth, previewHeight);
                    PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                            rotated, previewHeight, previewWidth, 0, 0,
                            previewHeight, previewWidth, false);
                    BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
                    Result result = reader.decodeWithState(bitmap);
                    if (result != null && result.getText() != null) {
                        done = true;
                        final String text = result.getText();
                        runOnUiThread(new Runnable() {
                            public void run() {
                                Intent out = new Intent();
                                out.putExtra("result", text);
                                setResult(RESULT_OK, out);
                                finish();
                            }
                        });
                    }
                } catch (Exception ignored) {
                    // no code in this frame; keep scanning
                } finally {
                    decoding = false;
                }
            }
        }, "ibaatha-qr-decode");
        t.setDaemon(true);
        t.start();
    }

    private static byte[] rotateY(byte[] data, int width, int height) {
        byte[] out = new byte[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                out[x * height + (height - 1 - y)] = data[y * width + x];
            }
        }
        return out;
    }

    private void releaseCamera() {
        try {
            if (camera != null) {
                camera.setPreviewCallback(null);
                camera.stopPreview();
                camera.release();
                camera = null;
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseCamera();
    }
}
