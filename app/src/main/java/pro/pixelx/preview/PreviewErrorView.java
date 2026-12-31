package pro.pixelx.preview;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Dedicated error screen shown when a layout XML has syntax or parsing errors instead of rendering
 * a broken or partially inflated layout.
 */
final class PreviewErrorView extends ScrollView {
    private final float density;

    PreviewErrorView(Context context, PreviewException error) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        setFillViewport(true);
        setBackgroundColor(0xFF16161A);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(24), dp(20), dp(28));
        addView(content, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header badge row.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header, marginBottom(dp(16)));

        TextView icon = new TextView(context);
        icon.setText("!");
        icon.setTextColor(0xFFFFFFFF);
        icon.setTextSize(18);
        icon.setTypeface(Typeface.DEFAULT_BOLD);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColor(0xFFD94A4A);
        icon.setBackground(iconBg);
        header.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout titleWrap = new LinearLayout(context);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        header.addView(titleWrap, tlp);

        TextView title = new TextView(context);
        title.setText("XML Layout Error");
        title.setTextColor(0xFFF2F2F7);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleWrap.addView(title);

        TextView subtitle = new TextView(context);
        subtitle.setText("Preview stopped to avoid showing a broken layout.");
        subtitle.setTextColor(0xFF9A9AA8);
        subtitle.setTextSize(12);
        titleWrap.addView(subtitle);

        // File + Line/Column chips.
        LinearLayout meta = new LinearLayout(context);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(meta, marginBottom(dp(14)));

        if (error.file != null) {
            meta.addView(chip(context, error.file.getName(), 0xFF262630, 0xFFD8D8E4));
        }
        if (error.line > 0) {
            String loc = error.column > 0
                    ? "Line " + error.line + ", Col " + error.column
                    : "Line " + error.line;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(8);
            meta.addView(chip(context, loc, 0xFF3E2022, 0xFFFF8A8A), lp);
        }

        // Error message card.
        TextView msg = new TextView(context);
        msg.setText(cleanMessage(error.details));
        msg.setTextColor(0xFFFFB4B4);
        msg.setTextSize(13.5f);
        msg.setLineSpacing(dp(3), 1f);
        msg.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable msgBg = new GradientDrawable();
        msgBg.setColor(0xFF261719);
        msgBg.setCornerRadius(dp(10));
        msgBg.setStroke(dp(1), 0x66FF6B6B);
        msg.setBackground(msgBg);
        content.addView(msg, marginBottom(dp(16)));

        // Offending XML snippet.
        if (error.rawXml != null && !error.rawXml.isEmpty()) {
            TextView snipLabel = new TextView(context);
            snipLabel.setText("Source Context");
            snipLabel.setTextColor(0xFF9A9AA8);
            snipLabel.setTextSize(12);
            snipLabel.setTypeface(Typeface.DEFAULT_BOLD);
            content.addView(snipLabel, marginBottom(dp(6)));

            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            GradientDrawable codeBg = new GradientDrawable();
            codeBg.setColor(0xFF0F0F13);
            codeBg.setCornerRadius(dp(10));
            codeBg.setStroke(dp(1), 0xFF2B2B36);
            hScroll.setBackground(codeBg);
            hScroll.setPadding(dp(0), dp(8), dp(0), dp(8));

            LinearLayout linesBox = new LinearLayout(context);
            linesBox.setOrientation(LinearLayout.VERTICAL);
            hScroll.addView(linesBox, new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            String[] lines = error.rawXml.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
            int target = error.line > 0 ? Math.min(error.line, lines.length) : 1;
            int start = Math.max(1, target - 4);
            int end = Math.min(lines.length, target + 4);
            int numWidth = String.valueOf(end).length();

            for (int ln = start; ln <= end; ln++) {
                boolean isErr = error.line > 0 && ln == target;
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(10), dp(2), dp(14), dp(2));
                if (isErr) row.setBackgroundColor(0x38FF5252);

                TextView gutter = new TextView(context);
                String num = String.format(java.util.Locale.ROOT, "%s%" + numWidth + "d  ",
                        isErr ? "> " : "  ", ln);
                gutter.setText(num);
                gutter.setTypeface(Typeface.MONOSPACE);
                gutter.setTextSize(12);
                gutter.setTextColor(isErr ? 0xFFFF6B6B : 0xFF5D5D6E);
                row.addView(gutter);

                TextView code = new TextView(context);
                code.setText(lines[ln - 1]);
                code.setTypeface(Typeface.MONOSPACE);
                code.setTextSize(12);
                code.setTextColor(isErr ? 0xFFFFFFFF : 0xFFC5C5D2);
                row.addView(code);

                linesBox.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            content.addView(hScroll, marginBottom(dp(18)));
        }

        TextView hint = new TextView(context);
        hint.setText("Press Back to return to the editor and fix the XML.");
        hint.setTextColor(0xFF777786);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        content.addView(hint);
    }

    private TextView chip(Context ctx, String text, int bgColor, int fgColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(6));
        tv.setBackground(bg);
        return tv;
    }

    private LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private static String cleanMessage(String msg) {
        if (msg == null) return "Unknown XML parsing error.";
        int pos = msg.indexOf(" (position:");
        if (pos > 0) return msg.substring(0, pos).trim();
        return msg.trim();
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
