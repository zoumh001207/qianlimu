package cn.crossdesk.mobile;

import android.view.View;

final class TestViews {
    private TestViews() {}

    // 根据实际点击区域查找设置项，兼容标题与摘要横排或竖排。
    static View clickableRow(View label) {
        View current = label;
        while (current != null && !current.isClickable() && current.getParent() instanceof View parent)
            current = parent;
        if (current == null || !current.isClickable()) throw new AssertionError("设置项没有可点击区域");
        return current;
    }
}
