package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

/** 千里目移动端的颜色、字号和控件样式。布局使用 dp，文字使用 sp。 */
final class MobileUi {
    // 调色板随系统深色模式切换；浅色值与原设计一致。Activity 未声明 uiMode
    // configChanges，切换深色时会重建并在此重新取值，静态引用读到的都是当前值。
    static boolean DARK;
    static int BACKGROUND=0xFFF4F7FB, SURFACE=Color.WHITE, SURFACE_SOFT=0xFFF9FBFF,
            INK=0xFF12233E, SECONDARY=0xFF50627C, LINE=0xFFDFE6F0,
            BLUE=0xFF205BE2, RED=0xFFBC2A37, RED_BG=0xFFBC2A37, GREEN=0xFF08785F,
            AMBER=0xFF9A5B00, SOFT_BLUE=0xFFEEF4FF, SOFT_AMBER=0xFFFFF4E3,
            SOFT_GREEN=0xFFE5F4E8, SOFT_RED=0xFFFFE8E6, SELECTED=0xFFD5E7FF,
            TRACK=0xFFE9E9EF, THUMB=Color.WHITE, FIELD_LINE=0xFFBDCCE0, CHEVRON=0xFFB7B7BD;
    // Match the iOS 26 Form sections and segmented Picker dimensions.
    // 分段控件是设置页主操作，高度由 32 提到 40 以接近 48dp 触控建议。
    static final int SETTINGS_CARD_RADIUS=17, SEGMENT_HEIGHT=40, SEGMENT_INSET=2;
    final Context context;
    MobileUi(Context context) {
        this.context=context;
        DARK=(context.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                ==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        // 进程存活时切换深浅会重建 Activity，两个分支都要完整赋值，不能只设深色。
        if(!DARK){
            BACKGROUND=0xFFF4F7FB;SURFACE=Color.WHITE;SURFACE_SOFT=0xFFF9FBFF;
            INK=0xFF12233E;SECONDARY=0xFF50627C;LINE=0xFFDFE6F0;
            BLUE=0xFF205BE2;RED=0xFFBC2A37;RED_BG=0xFFBC2A37;GREEN=0xFF08785F;
            AMBER=0xFF9A5B00;SOFT_BLUE=0xFFEEF4FF;SOFT_AMBER=0xFFFFF4E3;
            SOFT_GREEN=0xFFE5F4E8;SOFT_RED=0xFFFFE8E6;SELECTED=0xFFD5E7FF;
            TRACK=0xFFE9E9EF;THUMB=Color.WHITE;FIELD_LINE=0xFFBDCCE0;CHEVRON=0xFFB7B7BD;
            return;
        }
        BACKGROUND=0xFF0C1424;SURFACE=0xFF17233C;SURFACE_SOFT=0xFF1E2E4E;
        INK=0xFFEAF0FF;SECONDARY=0xFFA9BCD9;LINE=0xFF2B3D61;
        BLUE=0xFF4576F7;RED=0xFFFF8A94;RED_BG=0xFFC93A47;GREEN=0xFF3ECF9F;
        AMBER=0xFFFFC56D;SOFT_BLUE=0xFF1D3159;SOFT_AMBER=0xFF3D2E14;
        SOFT_GREEN=0xFF14382B;SOFT_RED=0xFF40202A;SELECTED=0xFF2A4A8A;
        TRACK=0xFF24365C;THUMB=0xFF3D5A8F;FIELD_LINE=0xFF3A4F78;CHEVRON=0xFF7286A8;
    }
    // 深色模式的文字和图标需要单独的前景色，实心按钮和选中底色保留原色。
    static int accent() { return DARK ? 0xFF8FB4FF : BLUE; }

    int dp(float value) { return Math.round(value*context.getResources().getDisplayMetrics().density); }
    GradientDrawable background(int color,int radius) {
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;
    }
    void card(View view,int radius) { GradientDrawable shape=background(SURFACE,radius);shape.setStroke(dp(.5f),LINE);view.setBackground(shape);view.setClipToOutline(true); }
    ImageView brand() {
        ImageView logo = new ImageView(context);
        logo.setImageResource(R.drawable.mobile_brand);
        logo.setBackground(background(BLUE, 10));
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setClipToOutline(true);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return logo;
    }

    // 以文字实际排版宽度决定是否换行，切换时保留原来的开关、焦点和选中状态。
    LinearLayout connectionHeader(TextView title, Switch toggle) {
        LinearLayout identity = row();
        identity.addView(brand(), size(34, 34));
        identity.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout row = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec);
                int flexible = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                title.measure(flexible, flexible);
                toggle.measure(flexible, flexible);
                int required = dp(34) + title.getMeasuredWidth() + toggle.getMeasuredWidth();
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && required > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                LinearLayout.LayoutParams identitySize = (LinearLayout.LayoutParams) identity.getLayoutParams();
                identitySize.width = stack ? -1 : 0;
                identitySize.weight = stack ? 0 : 1;
                LinearLayout.LayoutParams toggleSize = (LinearLayout.LayoutParams) toggle.getLayoutParams();
                toggleSize.width = stack ? -1 : -2;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(identity, size(-2, -2));
        toggle.setMinimumHeight(dp(48));
        row.addView(toggle, size(-2, -2));
        return row;
    }

    // 与桌面端使用相同的设备配色。加载到上次的桌面预览后，整组占位内容会一起隐藏。
    LinearLayout platformLabel(FrameLayout preview, String platform) {
        boolean laptop = "macos".equals(platform);
        boolean terminal = "linux".equals(platform);
        int ink = DARK ? (laptop ? 0xFF5FD3B3 : terminal ? 0xFFA9B8FF : 0xFF8FB4FF)
                : laptop ? 0xFF116557 : terminal ? 0xFF404F95 : 0xFF2154B6;
        preview.setBackgroundColor(DARK ? (laptop ? 0xFF14382F : terminal ? 0xFF232B52 : 0xFF1B3057)
                : laptop ? 0xFFE2F5F1 : terminal ? 0xFFEBEFFF : 0xFFE6F1FF);
        String title = laptop ? "macOS" : terminal ? "Linux" : "windows".equals(platform)
                ? "Windows" : L10n.tr("远程电脑");
        TextView name = text(title, 14, true);
        name.setMaxLines(2);
        name.setGravity(Gravity.CENTER);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTextColor(ink);
        // 使用译文的单行实际宽度，避免英文等长名称在窄卡片上被图标挤掉。
        LinearLayout label = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
                float required = dp(22) + dp(7) + android.text.Layout.getDesiredWidth(title, name.getPaint());
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && required > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                name.setPaddingRelative(stack ? 0 : dp(7), stack ? dp(3) : 0, 0, 0);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(8), dp(13), dp(8), 0);
        label.addView(icon(laptop ? "laptop" : terminal ? "terminal" : "display", ink), size(22, 22));
        label.addView(name, size(-2, -2));
        preview.addView(label, new FrameLayout.LayoutParams(-1, -1));
        return label;
    }

    // 文本框的焦点轮廓由系统焦点状态驱动，不覆盖输入组件的业务监听。
    void accountInput(EditText field) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        GradientDrawable active = background(SURFACE, 12);
        active.setStroke(dp(2), BLUE);
        GradientDrawable normal = background(SURFACE, 12);
        normal.setStroke(dp(1), FIELD_LINE);
        states.addState(new int[]{android.R.attr.state_focused}, active);
        states.addState(new int[]{}, normal);
        field.setBackground(states);
    }
    FrameLayout shadowCard(View content,int radius) {
        card(content,radius);
        FrameLayout wrapper=new FrameLayout(context);
        wrapper.setClipChildren(false);wrapper.setClipToPadding(false);
        wrapper.setBackground(new CardShadow(dp(radius),dp(14),dp(5)));
        wrapper.addView(content,new FrameLayout.LayoutParams(-1,-2));
        return wrapper;
    }
    LinearLayout column() { LinearLayout v=new LinearLayout(context);v.setOrientation(LinearLayout.VERTICAL);return v; }
    LinearLayout pageColumn(int maxWidth) {
        LinearLayout v=new LinearLayout(context){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                if(maxWidth>0&&MeasureSpec.getSize(widthSpec)>dp(maxWidth))
                    widthSpec=MeasureSpec.makeMeasureSpec(dp(maxWidth),MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        v.setOrientation(LinearLayout.VERTICAL);return v;
    }
    LinearLayout row() { LinearLayout v=new LinearLayout(context);v.setGravity(Gravity.CENTER_VERTICAL);return v; }
    // 用当前语言、字体和可见宽度判断两侧能否并排。换行后操作仍跟在对应的内容之后。
    LinearLayout actionRow(View content, View action, java.util.function.IntSupplier minimumContentWidth,
                           boolean fullWidthAction) {
        return actionRow(content, action, minimumContentWidth, fullWidthAction, 0);
    }

    LinearLayout actionRow(View content, View action, java.util.function.IntSupplier minimumContentWidth,
                           boolean fullWidthAction, int gapDp) {
        LinearLayout line = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec) - getPaddingStart() - getPaddingEnd();
                int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                action.measure(free, free);
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        && minimumContentWidth.getAsInt() + action.getMeasuredWidth() + dp(gapDp) > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                var first = (LayoutParams) content.getLayoutParams();
                first.width = stack ? LayoutParams.MATCH_PARENT : 0;
                first.weight = stack ? 0 : 1;
                var last = (LayoutParams) action.getLayoutParams();
                last.width = stack && fullWidthAction ? LayoutParams.MATCH_PARENT : LayoutParams.WRAP_CONTENT;
                last.gravity = stack ? Gravity.END : Gravity.CENTER_VERTICAL;
                last.setMarginStart(stack ? 0 : dp(gapDp));
                last.resolveLayoutDirection(getLayoutDirection());
                last.topMargin = stack ? dp(Math.max(4, gapDp)) : 0;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        line.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        line.addView(content, size(-1, -2));
        line.addView(action, size(-2, -2));
        return line;
    }

    record ValueRow(LinearLayout view, TextView detail, Icon arrow) {}

    // 标题和状态能并排时紧凑展示，空间不够就把状态移到第二行。箭头、更新提示始终在整行末尾。
    ValueRow valueRow(TextView title, TextView detail, Icon arrow, int arrowSize) {
        var line = row();
        detail.setGravity(Gravity.START);
        LinearLayout labels = actionRow(title, detail, () -> title.getPaddingStart() + title.getPaddingEnd()
                + (int) Math.ceil(android.text.Layout.getDesiredWidth(title.getText(), title.getPaint())), true);
        remeasureOnChange(title);
        remeasureOnChange(detail);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        line.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(arrow, size(arrowSize, arrowSize));
        return new ValueRow(line, detail, arrow);
    }

    // 标题与值换行后都占满整行。若行高不变，TextView 会跳过重新测量，缩短文字也无法恢复并排。
    static void remeasureOnChange(TextView text) {
        text.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(android.text.Editable value) { text.requestLayout(); }
        });
    }

    void compactHint(EditText editor, String shortHint) {
        compactHint(editor, shortHint, shortHint);
    }

    void compactHint(EditText editor, String shortHint, String minimalHint) {
        String fullHint = editor.getHint().toString();
        editor.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int available = r - l - editor.getCompoundPaddingLeft() - editor.getCompoundPaddingRight();
            String hint = android.text.Layout.getDesiredWidth(fullHint, editor.getPaint()) <= available
                    ? fullHint : android.text.Layout.getDesiredWidth(shortHint, editor.getPaint()) <= available
                    ? shortHint : minimalHint;
            if (!hint.contentEquals(editor.getHint())) editor.setHint(hint);
        });
    }

    // 长标题和开关在窄屏上按语言断词，避免复合词被拆得只剩一个字母独占一行。
    static void wrapLabel(TextView label) {
        if (android.os.Build.VERSION.SDK_INT >= 29)
            label.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        label.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_FULL);
    }

    TextView text(String title,int size,boolean bold) {
        TextView v=new TextView(context);v.setText(title);v.setTextSize(size);v.setTextColor(INK);v.setIncludeFontPadding(false);
        if(bold)v.setTypeface(null,Typeface.BOLD);return v;
    }
    TextView action(String title,int color,Runnable click) {
        TextView v=text(title,16,true);v.setGravity(Gravity.CENTER);v.setTextColor(color);
        v.setSingleLine();v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setMinHeight(dp(48));v.setClickable(true);v.setFocusable(true);v.setOnClickListener(ignored->click.run());
        v.setAccessibilityDelegate(new View.AccessibilityDelegate(){@Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName("android.widget.Button");}});
        return v;
    }
    TextView primary(String title,Runnable click) {
        TextView v=action(title,Color.WHITE,click);
        v.setSingleLine(false);v.setMaxLines(2);v.setEllipsize(android.text.TextUtils.TruncateAt.END);v.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        GradientDrawable shape = background(DARK ? 0xFF2458CE : BLUE, 10);
        android.content.res.ColorStateList ripple = android.content.res.ColorStateList.valueOf(0x45FFFFFF);
        v.setBackground(new android.graphics.drawable.RippleDrawable(ripple, shape, null));
        return v;
    }
    View iconButton(String icon,String label,Runnable click) {
        return iconButton(new Icon(context, icon, INK), label, view -> click.run());
    }
    View iconButton(Icon glyph, String label, View.OnClickListener click) {
        FrameLayout box = new FrameLayout(context);
        box.setBackground(background(SURFACE, 10));
        box.addView(glyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        box.setContentDescription(label);
        box.setClickable(true);
        box.setFocusable(true);
        box.setOnClickListener(click);
        return box;
    }
    Icon icon(String name,int color) { return new Icon(context,name,color); }
    void gap(LinearLayout parent,int height){parent.addView(new View(context),new LinearLayout.LayoutParams(1,dp(height)));}
    View divider(LinearLayout parent) {
        View line = new View(context);
        line.setBackgroundColor(LINE);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(.5f)));
        return line;
    }
    LinearLayout.LayoutParams size(int width,int height){return new LinearLayout.LayoutParams(width<0?width:dp(width),height<0?height:dp(height));}
    /** The iOS connection panel uses black at 5.5%, blur 14, y 5, rather than elevation. */
    static final class CardShadow extends Drawable {
        private final Paint bitmapPaint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        private final float cornerRadius,blurRadius,offsetY;
        private final int inset;
        private Bitmap bitmap;
        CardShadow(float cornerRadius,float blurRadius,float offsetY) {
            this.cornerRadius=cornerRadius;this.blurRadius=blurRadius;this.offsetY=offsetY;
            inset=(int)Math.ceil(blurRadius*2+Math.abs(offsetY));
        }
        @Override protected void onBoundsChange(Rect bounds) {
            bitmap=null;
            if(bounds.isEmpty())return;
            // Render once on a bitmap canvas: shadow layers need software rendering on API 26.
            bitmap=Bitmap.createBitmap(bounds.width()+inset*2,bounds.height()+inset*2,Bitmap.Config.ARGB_8888);
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            Paint shadowPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
            shadowPaint.setColor(Color.WHITE);
            shadowPaint.setShadowLayer(blurRadius,0,offsetY,Color.argb(Math.round(255*.055f),0,0,0));
            new Canvas(bitmap).drawRoundRect(inset,inset,inset+bounds.width(),inset+bounds.height(),cornerRadius,cornerRadius,shadowPaint);
        }
        @Override public void draw(Canvas canvas) {
            if(bitmap!=null)canvas.drawBitmap(bitmap,getBounds().left-inset,getBounds().top-inset,bitmapPaint);
        }
        @Override public void setAlpha(int alpha) { bitmapPaint.setAlpha(alpha);invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { bitmapPaint.setColorFilter(filter);invalidateSelf(); }
        // Drawable still requires this abstract method, including on API 26.
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
    @android.annotation.SuppressLint("ViewConstructor") // Programmatic icon primitive, not inflated from XML.
    static final class Icon extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG); private String name;
        private static final float[] TOOTH_ANGLES = {-17, -10, 10, 17};
        private final Path outline = new Path();
        // 同一图标中的各条线依次绘制，绘制完的路径可直接复用。
        private Path newOutline() {
            outline.rewind();
            outline.setFillType(Path.FillType.WINDING);
            return outline;
        }
        Icon(Context context,String name,int color){super(context);this.name=name;paint.setColor(color);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void setName(String value){if(name.equals(value))return;name=value;invalidate();}
        @Override protected void onDraw(Canvas c){
            c.save();c.scale(getWidth()/24f,getHeight()/24f);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            // 导航图标跟随阅读方向，传输状态和远端指针保持原方向。
            if (getLayoutDirection() == LAYOUT_DIRECTION_RTL &&
                    (name.equals("next") || name.equals("back") || name.equals("arrow")))
                c.scale(-1f, 1f, 12f, 12f);
            switch(name){
                case "signal":
                    paint.setStrokeWidth(3);path(c,3,20,3,17);path(c,9,20,9,13);
                    path(c,15,20,15,9);path(c,21,20,21,4);break;
                case "hangup":
                    path(c,3,3,21,21);path(c,3,7,4,12,8,17,12,20,17,21);
                    path(c,7,13,10,11);path(c,13,17,15,14);path(c,19,15,21,16,21,18);break;
                case "pen":
                    path(c,3,21,4,16,17,3,20,3,21,5,21,7,8,20,3,21);path(c,15,5,19,9);break;
                case "undo":path(c,9,5,4,10,9,15);path(c,4,10,16,10,20,13,20,17,17,20,11,20);break;
                case "erase":
                    path(c,3,6,21,6);path(c,9,6,9,3,15,3,15,6);path(c,5,6,6,21,18,21,19,6);
                    path(c,10,10,10,17);path(c,14,10,14,17);break;
                case "mute":path(c,3,9,7,9,12,4,12,20,7,15,3,15,3,9);path(c,16,9,22,15);path(c,22,9,16,15);break;
                case "star":
                case "star-filled":
                    if ("star-filled".equals(name)) paint.setStyle(Paint.Style.FILL_AND_STROKE);
                    path(c,12,2.5f,15,8.6f,21.7f,9.6f,16.9f,14.3f,18,21,12,17.8f,6,21,7.1f,14.3f,2.3f,9.6f,9,8.6f,12,2.5f);
                    break;
                case "search":
                    c.drawCircle(10.5f,10.5f,7.5f,paint);path(c,16,16,21,21);break;
                case "plus":path(c,3,12,21,12);path(c,12,3,12,21);break;
                case "next":path(c,9,5,16,12,9,19);break;
                case "down":path(c,5,9,12,16,19,9);break;
                case "transfer":
                    path(c,21,7,3,7);path(c,7,3,3,7,7,11);
                    path(c,3,17,21,17);path(c,17,13,21,17,17,21);break;
                case "upload":
                case "download":
                    path(c,3,15,3,20,21,20,21,15);
                    path(c,12,3,12,15);
                    if (name.equals("upload")) path(c,7,8,12,3,17,8);
                    else path(c,7,10,12,15,17,10);
                    break;
                case "user":
                    c.drawCircle(12,7,4.5f,paint);c.drawArc(4,13,20,30,180,180,false,paint);break;
                case "help":
                    c.drawCircle(12,12,9.5f,paint);c.drawArc(9,6,15,12,180,164,false,paint);
                    path(c,15,9,14,11,12,12.5f,12,13.5f);c.drawPoint(12,17.2f,paint);break;
                case "more":
                    paint.setStyle(Paint.Style.FILL);
                    for (int x=4; x<=20; x+=8) c.drawCircle(x,12,1.9f,paint);break;
                case "all-windows":
                    paint.setStyle(Paint.Style.FILL);
                    for(int x=1;x<=13;x+=12)for(int y=1;y<=13;y+=12)c.drawRect(x,y,x+10,y+10,paint);
                    break;
                case "tick":path(c,4,12,9,17,20,6);break;
                case "settings":
                    Path gear=newOutline();
                    for(int tooth=0;tooth<8;tooth++){
                        for(int corner=0;corner<4;corner++){
                            double angle=Math.toRadians(tooth*45-90+TOOTH_ANGLES[corner]);
                            float radius=corner==0||corner==3?7.5f:10f;
                            float x=12+radius*(float)Math.cos(angle),y=12+radius*(float)Math.sin(angle);
                            if(tooth==0&&corner==0)gear.moveTo(x,y);else gear.lineTo(x,y);
                        }
                    }
                    gear.close();c.drawPath(gear,paint);c.drawCircle(12,12,3.2f,paint);break;
                case "envelope":
                    c.drawRoundRect(2,5,22,19,2,2,paint);path(c,3,6,12,13,21,6);break;
                case "clock":
                    c.drawCircle(12,12,9,paint);path(c,12,7,12,12,15.5f,14);break;
                case "wastebasket":
                    path(c,3,6,21,6);path(c,9,6,9,3,15,3,15,6);
                    path(c,5,6,6,21,18,21,19,6);path(c,10,10,10,17);path(c,14,10,14,17);break;
                case "qualityMenu":path(c,6,9,12,15,18,9);break;
                case "history":
                    c.drawArc(4,4,21,21,215,315,false,paint);path(c,3,4,3,10,9,10);path(c,12,7,12,13,16,15);break;
                case "back":path(c,15,4,7,12,15,20);break;
                case "rotate":
                    c.drawRoundRect(8,5,16,19,1.5f,1.5f,paint);
                    c.drawArc(2,2,22,22,155,105,false,paint);path(c,2,12,3,16,6,13);
                    c.drawArc(2,2,22,22,335,105,false,paint);path(c,18,11,21,8,22,12);break;
                case "refresh":c.drawArc(4,4,20,20,35,310,false,paint);path(c,20,3,20,9,14,9);break;
                case "close":path(c,6,6,18,18);path(c,18,6,6,18);break;
                case "arrow":path(c,4,12,20,12);path(c,14,6,20,12,14,18);break;
                case "keyboard_hide":
                    c.drawRoundRect(2,2,22,16,2,2,paint);for(int y=6;y<=9;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,13,17,13,paint);path(c,7,20,12,23,17,20);break;
                case "gamepad":
                    path(c,2,16,4,7,7,5,17,5,20,7,22,16,20,19,17,18,14,15,10,15,7,18,4,19,2,16);
                    path(c,6,10,10,10);path(c,8,8,8,12);c.drawPoint(15,11,paint);c.drawPoint(18,9,paint);break;
                case "keyboard":
                    c.drawRoundRect(2,5,22,19,3,3,paint);for(int y=9;y<=12;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,16,17,16,paint);break;
                case "phone":
                    c.drawRoundRect(5.5f,2,18.5f,22,2.5f,2.5f,paint);
                    path(c,10,18.7f,14,18.7f);
                    break;
                case "laptop":
                    c.drawRoundRect(4,4,20,16,2,2,paint);
                    path(c,2,16,22,16,21,19,19,20,5,20,3,19,2,16);
                    path(c,11,17,13,17);
                    break;
                case "terminal":
                    c.drawRoundRect(2.25f,3,21.75f,21,3,3,paint);
                    path(c,6.6f,8.6f,9.9f,12,6.6f,15.4f);
                    path(c,13,15.4f,17.4f,15.4f);
                    break;
                case "display":
                case "monitor_eye":
                    c.drawRoundRect(2,3,22,17,2,2,paint);
                    path(c,12,17,12,21);
                    path(c,7,21,17,21);
                    if (name.equals("display")) break;
                    Path eye = newOutline();
                    eye.setFillType(Path.FillType.EVEN_ODD);
                    eye.moveTo(5,10);
                    eye.quadTo(12,2,19,10);
                    eye.quadTo(12,18,5,10);
                    eye.close();
                    eye.addCircle(12,10,2.3f,Path.Direction.CCW);
                    eye.addCircle(12,10,1,Path.Direction.CW);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawPath(eye,paint);
                    break;
                case "sliders":
                    for(int y=6;y<=18;y+=6){c.drawLine(3,y,21,y,paint);c.drawCircle(y==12?15:8,y,2,paint);}break;
                case "microphone":c.drawRoundRect(9,2,15,14,3,3,paint);c.drawArc(5,4,19,18,0,180,false,paint);path(c,12,18,12,22);path(c,8,22,16,22);break;
                case "audio":path(c,3,9,7,9,12,4,12,20,7,15,3,15,3,9);c.drawArc(10,5,21,19,-65,130,false,paint);break;
                case "touchpad":
                    c.drawRoundRect(2,4,22,20,2,2,paint);
                    path(c,2,14,22,14);
                    path(c,12,14,12,20);
                    break;
                case "mouse":c.drawRoundRect(5,2,19,22,7,7,paint);path(c,12,3,12,10);break;
                case "cursor_lock":
                    path(c, 1,2, 13,10, 7,11, 10,17, 7,18.5f, 4,12, 1,16, 1,2);
                    c.drawRoundRect(12.5f,16,20,22,1.5f,1.5f,paint);
                    break;
                case "cursor_shackle":
                    c.drawLine(14,16,14,12.5f,paint);
                    c.drawArc(14,10.25f,18.5f,14.75f,180,180,false,paint);
                    c.drawLine(18.5f,12.5f,18.5f,16,paint);
                    break;
                case "folder":path(c,2,19,2,5,9,5,12,8,22,8,22,19,2,19);break;
                case "chart":path(c,3,3,3,21,22,21);path(c,7,17,7,13);path(c,12,17,12,8);path(c,18,17,18,4);break;
                case "lock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,180,false,paint);c.drawPoint(12,16,paint);break;
                case "key":
                    paint.setStyle(Paint.Style.FILL);c.drawCircle(7,8,5,paint);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(4);path(c,10,11,19,20);path(c,15,16,18,13);path(c,18,19,21,16);
                    paint.setStyle(Paint.Style.FILL);int keyColor=paint.getColor();paint.setColor(Color.WHITE);c.drawCircle(6,7,1.5f,paint);paint.setColor(keyColor);break;
                case "unlock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,150,false,paint);c.drawPoint(12,16,paint);break;
                case "clipboard":c.drawRoundRect(4,4,20,22,2,2,paint);c.drawRoundRect(8,2,16,7,2,2,paint);break;
                case "eye":path(c,2,12,6,7,12,5,18,7,22,12,18,17,12,19,6,17,2,12);c.drawCircle(12,12,3,paint);break;
                case "eye_off":
                    Path hiddenEye=newOutline();
                    hiddenEye.moveTo(10,5);hiddenEye.cubicTo(15,4,19,8,22,12);
                    hiddenEye.quadTo(20.4f,14.7f,18,17);
                    hiddenEye.moveTo(6,6);hiddenEye.quadTo(3.5f,8.5f,2,12);
                    hiddenEye.cubicTo(7,20,13,21,18,17);
                    hiddenEye.moveTo(10,10);hiddenEye.cubicTo(8,13,11,16,14,14);
                    c.drawPath(hiddenEye,paint);path(c,3,3,21,21);break;
                default:c.drawCircle(12,12,9,paint);path(c,12,10,12,17);c.drawPoint(12,6,paint);
            }c.restore();
        }
        private void path(Canvas c,float... values){Path p=newOutline();p.moveTo(values[0],values[1]);for(int i=2;i<values.length;i+=2)p.lineTo(values[i],values[i+1]);c.drawPath(p,paint);}
    }
}
