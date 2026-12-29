package com.galeria.propia;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.ImageView;

public class ViewerActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ImageView view = new ImageView(this);
        view.setBackgroundColor(Color.BLACK);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageURI(getIntent().getData());
        setContentView(view);
        view.setOnClickListener(v -> finish());
    }
}
