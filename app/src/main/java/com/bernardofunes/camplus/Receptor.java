package com.bernardofunes.camplus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class Receptor extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Actualizador.RESULTADO.equals(i.getAction())) Actualizador.resultado(c, i);
    }
}
