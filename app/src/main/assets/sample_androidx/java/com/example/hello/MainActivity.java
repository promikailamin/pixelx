package com.example.hello;

import androidx.appcompat.app.AppCompatActivity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

public class MainActivity extends AppCompatActivity {
    private int taps;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        TextView text = findViewById(R.id.text);
        Button button = findViewById(R.id.button);
        // A lambda on purpose: proves ECJ (-1.8) + D8 desugaring work.
        button.setOnClickListener(v -> text.setText("Tapped " + (++taps) + " times"));
    }
}
