package br.com.tchello.pace;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import static br.com.tchello.pace.ActivityRows.*;

/** The ranking supplies the scope. Never add cache or reasoning to token counts. */
final class SessionSheet {
    private static final String LIMIT = "Uso estimado do limite semanal";

    static void show(Main a, SetOfRows set, Row row) {
        boolean named = set.filter != 1 && set.filter != 3;
        // Tapping a bar narrows the rows, not the period that determined the ranking's unit.
        SetOfRows period = set;
        if (!set.preview && a.scope == Screen.DAY && a.hour >= 0 && set.from > 0 && set.to-set.from <= 3600) {
            long day = Screen.day(set.from);
            period = new SetOfRows(set.source, Screen.start(day), Screen.start(day+1), set.filter, false, set.subscription);
        }
        boolean estimates = period.ledger && (a.metric < 0 || Double.isFinite(row.pp)) && available(a, period);
        boolean share = estimates && validShare(row.pp, row.origins, row.origin);
        int selected = set.events ? EVENTS : a.metric;
        if (selected < 0) {
            Row total = estimates ? null : totals(a, period);
            selected = estimates ? WEEKLY : (total == null ? row : total).metric(-1);
        }
        boolean fallback = selected == WEEKLY && !share;
        int metric = fallback ? row.metric(-1) : selected;
        int field = metric == EVENTS ? 0 : metric;
        boolean missing = metric != WEEKLY && row.known[field] == 0;
        boolean partial = metric != WEEKLY && !missing && row.known[field] < row.n;
        String unit = metric == WEEKLY ? LIMIT : METRICS[metric];
        String value = metric == WEEKLY ? weekly(a, row.pp) : missing ? "Sem dados" : count(row.values[field]);

        LinearLayout body = a.box(false);
        int inset = a.dp(a.large() || a.narrow() ? 16 : 22);
        body.setPadding(inset, a.dp(18), inset, a.dp(4));
        body.setBackgroundColor(a.bg);
        String place = named ? channel(a, row.agent, row.id) : "";
        String title = named ? label(a, row.agent, row.id) : row.title(a, set);
        String routine = named ? safe(a.s.routine(row.agent, row.id)) : "";
        if (title.isEmpty()) title = !routine.isEmpty() ? routine : !place.isEmpty() ? place
                : "rotina".equals(row.kind) ? "Rotina" : "chat".equals(row.kind) ? "Conversa" : "Atividade";
        TextView heading = a.label(title, 20, a.fg);
        heading.setTag("session-title");
        heading.setAccessibilityHeading(true);
        body.addView(heading, -1, -2);
        String who = named ? name(row.agent) : "";
        String context = place.isEmpty() || place.equalsIgnoreCase(title) ? who : place;
        String when = range(a, set, row.first, row.last);
        if (context.isEmpty() || context.equalsIgnoreCase(title)) context = "";
        body.addView(a.label(context.isEmpty() ? when : context + " · " + when, 14, a.muted), -1, -2);

        TextView amount = a.label(value, missing ? 22 : a.large() ? 30 : 36, a.accent);
        amount.setTag("session-amount");
        amount.setPadding(0, a.dp(16), 0, 0);
        String caption = unit + (partial ? " · parcial" : "");
        amount.setContentDescription(caption + ": " + value);
        body.addView(amount, -1, -2);
        TextView legend = a.label(caption, 15, a.fg);
        legend.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(legend, -1, -2);
        if (fallback) body.addView(a.label("Estimativa semanal indisponível", 14, a.muted), -1, -2);
        if (set.events) body.addView(a.label("Registros não são chamadas ao modelo.", 14, a.muted), -1, -2);

        body.addView(new View(a), -1, a.dp(10));
        if (!set.events) {
            for (int i : new int[]{2, 1, 0}) if (i != metric && row.known[i] > 0)
                counter(a, body, row, i);
        }
        int children = named && set.ledger ? a.s.delegates(row.agent, row.id) : 0;
        if (children > 0) body.addView(a.label(count(children) + (children == 1 ?
                " delegação confirmada" : " delegações confirmadas"), 14, a.muted), -1, -2);

        String agent = who.equalsIgnoreCase(context) || who.equalsIgnoreCase(title) ? "" : who;
        String task = routine.equalsIgnoreCase(title) || routine.equalsIgnoreCase(context) ? "" : routine;
        disclosure(a, body, "session-more", "Ver detalhes", "Ocultar detalhes", details -> {
            if (!task.isEmpty()) details.addView(a.label(task, 15, a.fg), -1, -2);
            if (!agent.isEmpty()) pair(a, details, "Agente", agent);
            if (!set.events) {
                if (row.modality() != null && !row.modality().isEmpty()) pair(a, details, "Origem", row.modality());
                if (share && metric != WEEKLY) pair(a, details, LIMIT, weekly(a, row.pp));
                for (int i=3; i<EVENTS; i++) if (i != metric && row.known[i] > 0)
                    counter(a, details, row, i);
            }
            if (set.from > 0 && set.to > set.from && set.to != Long.MAX_VALUE) {
                String filter = range(a, set, set.from, set.to-1);
                if (!filter.equals(when)) pair(a, details, "Filtro", filter);
            }
            if (named) {
                TextView alias = link(a, "Apelido neste aparelho", () -> rename(a, set, row));
                alias.setTag("session-alias");
                details.addView(alias, -1, -2);
            }
            if (row.n == 1) intervals(a, details, set, row, 0);
            else if (row.n > 1) disclosure(a, details, "session-intervals", "Ver " + count(row.n) + " intervalos",
                    "Ocultar intervalos", items -> {
                        items.setTag("session-items");
                        intervals(a, items, set, row, 0);
                    });
        });
        ScrollView scroll = new ScrollView(a);
        scroll.setTag("session-scroll");
        scroll.addView(body, -1, -2);
        a.showDialog(a.alert().setView(scroll).setPositiveButton("Fechar", null).create());
    }

    static boolean validShare(double pp, int origins, String origin) {
        return Double.isFinite(pp) && pp >= 0 && pp <= 100 && origins == 1 && "assinatura".equals(origin);
    }

    private static void counter(Main a, LinearLayout parent, Row row, int i) {
        pair(a, parent, LABELS[i] + (row.known[i] < row.n ? " · parcial" : ""), count(row.values[i]));
    }

    private static void pair(Main a, LinearLayout parent, String key, String value) {
        TextView label = a.label(key, 15, a.muted);
        TextView number = PaceUI.weight(a.label(value, 15, a.fg), 520);
        int gap = a.dp(14);
        // Measure against the dialog's actual column, including nonlinear font scaling.
        LinearLayout line = new LinearLayout(a) {
            @Override protected void onMeasure(int width, int height) {
                boolean stack = label.getPaint().measureText(key) + number.getPaint().measureText(value)
                        + gap > MeasureSpec.getSize(width);
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                number.setGravity((stack ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL);
                super.onMeasure(width, height);
            }
        };
        line.setScreenReaderFocusable(true);
        line.setBaselineAligned(false);
        line.addView(label, -2, -2);
        line.addView(number, -1, -2);
        parent.addView(line, -1, -2);
    }

    private static void disclosure(Main a, LinearLayout parent, String tag, String show, String hide,
                                   java.util.function.Consumer<LinearLayout> populate) {
        LinearLayout content = a.box(false);
        content.setVisibility(View.GONE);
        TextView button = link(a, show, () -> {});
        button.setTag(tag);
        button.setOnClickListener(v -> {
            boolean open = content.getVisibility() != View.VISIBLE;
            if (open && content.getChildCount() == 0) populate.accept(content);
            content.setVisibility(open ? View.VISIBLE : View.GONE);
            button.setText(open ? hide : show);
        });
        parent.addView(button, -1, -2);
        parent.addView(content, -1, -2);
    }
}
