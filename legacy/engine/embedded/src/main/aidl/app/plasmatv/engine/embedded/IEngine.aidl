package app.plasmatv.engine.embedded;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
interface IEngine {
    Bundle call(String operation, in Bundle arguments, in ParcelFileDescriptor torrent);
}
