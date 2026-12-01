package com.anodeh.messenger;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(AnodehNativePlugin.class);
        super.onCreate(savedInstanceState);
    }
}
