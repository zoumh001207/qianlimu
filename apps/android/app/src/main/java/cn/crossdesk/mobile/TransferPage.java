package cn.crossdesk.mobile;

import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 当前页的传输记录。只搜索可见文件名、当前设备显示名和设备码，离开页面后不保存查询或视图。 */
final class TransferPage {
    private final MobileUi ui;
    private final WorkspaceViews views;
    private final LinearLayout stack, results, panel;
    private final TransferHistory history;
    private final Supplier<Map<String, String>> readLabels;
    private Map<String, String> labels;
    private final Runnable start;
    private final IntConsumer remember;
    private final Map<TransferHistory.Entry, View> rows = new IdentityHashMap<>();
    private int tab;
    private EditText input;
    private View searchButton;

    TransferPage(MobileUi ui, WorkspaceViews views, LinearLayout stack, TransferHistory history,
                 Supplier<Map<String, String>> readLabels, Runnable start, IntConsumer remember) {
        this.ui = ui;
        this.views = views;
        this.stack = stack;
        this.history = history;
        this.readLabels = readLabels;
        this.start = start;
        this.remember = remember;
        results = ui.column();
        panel = views.whitePanel();
    }

    void toolbar(LinearLayout root, Runnable search, Runnable help) {
        var bar = views.toolbar(root, L10n.tr("文件传输"));
        searchButton = views.tool("search", L10n.tr("搜索文件"), MobileUi.INK, 22, search);
        bar.addView(searchButton, ui.size(48, 48));
        bar.addView(views.tool("help", L10n.tr("使用帮助"), MobileUi.INK, 22, help), ui.size(48, 48));
    }

    void show(int selected, EditText search) {
        tab = selected;
        input = search;
        renderTabs();
        renderResults();
    }

    private void renderTabs() {
        stack.removeAllViews();
        // 查找只筛选列表，不改变分类顺序。最后一项状态改变时仍可从空页切回全部。
        boolean review = tab == 3 || history.rows.stream().anyMatch(TransferHistory.Entry::needsReview);
        String[] labels = review
                ? new String[]{L10n.tr("全部"), L10n.tr("传输中"), L10n.tr("已完成"), L10n.tr("需关注")}
                : new String[]{L10n.tr("全部"), L10n.tr("传输中"), L10n.tr("已完成")};
        var bar = views.filterBar(stack, labels, tab, next -> {
            if (tab == next) return;
            remember.accept(next);
            tab = next;
            renderTabs();
            renderResults();
        });
        boolean hasRecords = !history.rows.isEmpty();
        if (searchButton != null) searchButton.setVisibility(hasRecords ? View.VISIBLE : View.GONE);
        if (hasRecords && input == null) bar.addView(views.transferButton(true, start), ui.size(-2, -2));
        ui.gap(stack, 12);
        stack.addView(results, ui.size(-1, -2));
    }

    void renderResults() {
        DeviceSearch query = new DeviceSearch(input == null ? "" : input.getText().toString());
        results.removeAllViews();
        panel.removeAllViews();
        for (var entry : history.rows) {
            if (!entry.matches(tab)) continue;
            // 空页之后到达的首条记录也需要别名。首次显示记录时才读取一次本地设备列表。
            if (labels == null) labels = readLabels.get();
            String label = labels.getOrDefault(entry.peer, "");
            if (!query.matchesTransfer(entry.name, label, entry.peer)) continue;
            if (panel.getChildCount() > 0) views.divider(panel);
            // 同名传输可以来自不同设备或时刻。按记录实例复用行，保留各自的展开状态。
            View row = rows.computeIfAbsent(entry, key -> views.transferRow(key, label));
            panel.addView(row, ui.size(-1, -2));
        }
        if (panel.getChildCount() == 0) {
            Runnable clear = history.rows.isEmpty() && tab != 3 ? null : this::clearFilters;
            views.transferEmpty(results, tab, !query.isEmpty(), start, clear);
        } else results.addView(panel, ui.size(-1, -2));
    }

    private void clearFilters() {
        if (tab != 0) {
            tab = 0;
            remember.accept(0);
            renderTabs();
        }
        if (input != null && input.length() != 0) input.setText("");
        else renderResults();
    }
}
