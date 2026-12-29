package pro.pixelx.complete;

import java.util.Arrays;
import java.util.List;

/** Lines almost every Java or Android project writes, for when the project itself is still small. */
final class Common {
    static final List<String> LINES = Arrays.asList(
            "public static void main(String[] args) {",
            "protected void onCreate(Bundle savedInstanceState) {",
            "super.onCreate(savedInstanceState);",
            "setContentView(R.layout.activity_main);",
            "protected void onResume() {", "super.onResume();",
            "protected void onPause() {", "super.onPause();",
            "protected void onDestroy() {", "super.onDestroy();",
            "public void onClick(View v) {",
            "public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {",
            "public int getItemCount() {",
            "public String toString() {",
            "public boolean equals(Object other) {",
            "public int hashCode() {",
            "public void run() {",
            "Intent intent = new Intent(this, MainActivity.class);",
            "startActivity(intent);",
            "Toast.makeText(this, \"\", Toast.LENGTH_SHORT).show();",
            "new Handler(Looper.getMainLooper()).post(() -> {",
            "runOnUiThread(() -> {",
            "new Thread(() -> {",
            "}).start();",
            "StringBuilder out = new StringBuilder();",
            "return out.toString();",
            "} catch (Exception e) {",
            "e.printStackTrace();",
            "Log.e(TAG, \"error\", e);",
            "if (savedInstanceState != null) {",
            "getSupportActionBar().setDisplayHomeAsUpEnabled(true);",
            "recyclerView.setLayoutManager(new LinearLayoutManager(this));",
            "recyclerView.setAdapter(adapter);",
            "adapter.notifyDataSetChanged();",
            "SharedPreferences prefs = getSharedPreferences(\"prefs\", MODE_PRIVATE);",
            "prefs.edit().putString(\"name\", name).apply();",
            "System.out.println();",
            "throw new IllegalArgumentException(\"\");",
            "public static final String TAG = \"MainActivity\";");

    private Common() {}
}
