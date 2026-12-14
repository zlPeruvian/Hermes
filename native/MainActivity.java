package pe.hermes.app;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

/** Registra el plugin propio HermesFile; sin esto la web no lo encuentra. */
public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(HermesFilePlugin.class);
        super.onCreate(savedInstanceState);
    }
}
