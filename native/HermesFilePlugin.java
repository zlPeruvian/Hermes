package pe.hermes.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;

import androidx.activity.result.ActivityResult;
import androidx.core.content.FileProvider;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

@CapacitorPlugin(name = "HermesFile")
public class HermesFilePlugin extends Plugin {

    /** Texto seleccionado en otra app (menú «Hermes» o Compartir), a la espera de que la web lo lea. */
    public static volatile String pendiente = null;

    @PluginMethod
    public void textoPendiente(PluginCall call) {
        JSObject out = new JSObject();
        String t = pendiente;
        pendiente = null;
        out.put("texto", t == null ? "" : t);
        call.resolve(out);
    }

    /** Abre el selector del sistema y guarda el permiso de lectura de forma permanente. */
    @PluginMethod
    public void pick(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "application/epub+zip"});
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(call, intent, "pickResult");
    }

    @ActivityCallback
    private void pickResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK
                || result.getData() == null
                || result.getData().getData() == null) {
            call.reject("cancelado");
            return;
        }
        Uri uri = result.getData().getData();
        try {
            getContext().getContentResolver()
                    .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        JSObject out = new JSObject();
        out.put("uri", uri.toString());
        out.put("name", nameOf(uri));
        call.resolve(out);
    }

    /** Lee el archivo por su dirección guardada y lo devuelve en base64. */
    @PluginMethod
    public void read(PluginCall call) {
        String s = call.getString("uri");
        if (s == null) {
            call.reject("sin uri");
            return;
        }
        Uri uri = Uri.parse(s);
        try (InputStream in = getContext().getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            if (in == null) {
                call.reject("sin acceso");
                return;
            }
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                bytes.write(buf, 0, n);
            }
            JSObject out = new JSObject();
            out.put("data", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP));
            out.put("name", nameOf(uri));
            call.resolve(out);
        } catch (Exception e) {
            call.reject("sin acceso: " + e.getMessage());
        }
    }

    /** Guarda un archivo (Excel, respaldo) en Descargas/Hermes. */
    @PluginMethod
    public void save(PluginCall call) {
        String name = call.getString("name");
        String mime = call.getString("mime", "application/octet-stream");
        String data = call.getString("data");
        if (name == null || data == null) {
            call.reject("faltan datos");
            return;
        }
        try {
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Hermes");
                Uri target = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (target == null) {
                    call.reject("no se pudo crear el archivo");
                    return;
                }
                try (OutputStream os = getContext().getContentResolver().openOutputStream(target)) {
                    if (os == null) {
                        call.reject("no se pudo escribir");
                        return;
                    }
                    os.write(bytes);
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Hermes");
                dir.mkdirs();
                try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
                    os.write(bytes);
                }
            }
            JSObject out = new JSObject();
            out.put("path", "Descargas/Hermes");
            call.resolve(out);
        } catch (Exception e) {
            call.reject("no se pudo guardar: " + e.getMessage());
        }
    }

    /* ---------- Escanear texto de un libro físico con la cámara ---------- */

    private File scanFile;

    /** Abre la cámara del sistema, toma una foto y devuelve la foto con las líneas de texto detectadas. */
    @PluginMethod
    public void scan(PluginCall call) {
        try {
            scanFile = new File(getContext().getCacheDir(), "hermes-scan.jpg");
            if (scanFile.exists()) scanFile.delete();
            Uri out = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".hermesscan", scanFile);
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, out);
            intent.setClipData(ClipData.newRawUri("", out));
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(call, intent, "scanResult");
        } catch (Exception e) {
            call.reject("no se pudo abrir la camara: " + e.getMessage());
        }
    }

    @ActivityCallback
    private void scanResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        final File f = scanFile;
        if (result.getResultCode() != Activity.RESULT_OK || f == null || !f.exists() || f.length() == 0) {
            call.reject("cancelado");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                procesarFoto(call, f);
            }
        }).start();
    }

    private void procesarFoto(final PluginCall call, final File f) {
        try {
            String path = f.getAbsolutePath();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            int max = Math.max(o.outWidth, o.outHeight), sample = 1;
            while (max / sample > 2600) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(path, o2);
            if (bmp == null) {
                call.reject("no se pudo leer la foto");
                return;
            }
            int rot = 0;
            try {
                ExifInterface ex = new ExifInterface(path);
                int ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (ori == ExifInterface.ORIENTATION_ROTATE_90) rot = 90;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_180) rot = 180;
                else if (ori == ExifInterface.ORIENTATION_ROTATE_270) rot = 270;
            } catch (Exception ignored) {
            }
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                Bitmap r = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (r != bmp) bmp.recycle();
                bmp = r;
            }
            final Bitmap fb = bmp;
            final int w = fb.getWidth(), h = fb.getHeight();
            float k = Math.min(1f, 1280f / Math.max(w, h));
            Bitmap th = k < 1f ? Bitmap.createScaledBitmap(fb, Math.round(w * k), Math.round(h * k), true) : fb;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            th.compress(Bitmap.CompressFormat.JPEG, 80, bo);
            final String img = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);

            final TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
            rec.process(InputImage.fromBitmap(fb, 0))
                    .addOnSuccessListener(new com.google.android.gms.tasks.OnSuccessListener<Text>() {
                        @Override
                        public void onSuccess(Text text) {
                            try {
                                JSArray lines = new JSArray();
                                int b = 0;
                                for (Text.TextBlock block : text.getTextBlocks()) {
                                    for (Text.Line line : block.getLines()) {
                                        Rect r = line.getBoundingBox();
                                        if (r == null) continue;
                                        JSObject l = new JSObject();
                                        l.put("t", line.getText());
                                        l.put("b", b);
                                        l.put("x", Math.max(0, r.left * 10000 / w));
                                        l.put("y", Math.max(0, r.top * 10000 / h));
                                        l.put("w", Math.max(1, r.width() * 10000 / w));
                                        l.put("h", Math.max(1, r.height() * 10000 / h));
                                        lines.put(l);
                                    }
                                    b++;
                                }
                                JSObject out = new JSObject();
                                out.put("image", img);
                                out.put("lines", lines);
                                call.resolve(out);
                            } catch (Exception e) {
                                call.reject("no se pudo preparar el texto: " + e.getMessage());
                            }
                            rec.close();
                            f.delete();
                        }
                    })
                    .addOnFailureListener(new com.google.android.gms.tasks.OnFailureListener() {
                        @Override
                        public void onFailure(Exception e) {
                            call.reject("no se pudo leer el texto: " + e.getMessage());
                            rec.close();
                        }
                    });
        } catch (Throwable t) {
            call.reject("no se pudo procesar la foto: " + t.getMessage());
        }
    }

    private String nameOf(Uri uri) {
        String name = "libro";
        try (Cursor c = getContext().getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) name = c.getString(i);
            }
        } catch (Exception ignored) {
        }
        return name;
    }
}
