package android.print;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;

/**
 * Writes a page as a PDF without the system's print window. The callbacks can only be made inside this package,
 * which is why this one small file is here.
 */
public final class PdfWriter {
    public interface Done { void finished(String error); }

    public static void write(PrintDocumentAdapter adapter, PrintAttributes attributes, ParcelFileDescriptor file, Done done) {
        adapter.onLayout(null, attributes, new CancellationSignal(), new PrintDocumentAdapter.LayoutResultCallback() {
            @Override public void onLayoutFinished(PrintDocumentInfo info, boolean changed) {
                adapter.onWrite(new PageRange[]{PageRange.ALL_PAGES}, file, new CancellationSignal(), new PrintDocumentAdapter.WriteResultCallback() {
                    @Override public void onWriteFinished(PageRange[] pages) { done.finished(pages != null && pages.length > 0 ? null : "No pages were written."); }
                    @Override public void onWriteFailed(CharSequence error) { done.finished(error == null ? "The PDF could not be written." : error.toString()); }
                });
            }
            @Override public void onLayoutFailed(CharSequence error) { done.finished(error == null ? "The PDF could not be laid out." : error.toString()); }
        }, null);
    }
    private PdfWriter() {}
}
