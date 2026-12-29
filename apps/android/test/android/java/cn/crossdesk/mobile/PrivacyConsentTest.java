package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PrivacyConsentTest {
    private SharedPreferences preferences;
    private Map<String,?> saved;

    @Before public void prepare(){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        preferences=context.getSharedPreferences("settings",Context.MODE_PRIVATE);saved=preferences.getAll();
        preferences.edit().remove("networkConsent").putString("host","127.0.0.1").putInt("port",1).commit();
    }
    @After public void restore(){
        SharedPreferences.Editor edit=preferences.edit();
        for(String key:new String[]{"networkConsent","host","port"}){
            edit.remove(key);Object value=saved.get(key);
            if(value instanceof Boolean)edit.putBoolean(key,(Boolean)value);
            else if(value instanceof String)edit.putString(key,(String)value);
            else if(value instanceof Integer)edit.putInt(key,(Integer)value);
        }
        edit.commit();
    }
    private static Object field(MainActivity activity,String name){
        try{var field=MainActivity.class.getDeclaredField(name);field.setAccessible(true);return field.get(activity);}
        catch(Exception error){throw new AssertionError(error);}
    }
    private static Dialog notice(MainActivity activity){
        Dialog dialog=(Dialog)field(activity,"privacyDialog");assertNotNull("An unconsented visit must prompt",dialog);assertTrue(dialog.isShowing());return dialog;
    }
    private static TextView findText(View view,String text){
        if(view instanceof TextView&&((TextView)view).getText().toString().equals(text))return (TextView)view;
        if(view instanceof ViewGroup){ViewGroup parent=(ViewGroup)view;for(int i=0;i<parent.getChildCount();i++){TextView found=findText(parent.getChildAt(i),text);if(found!=null)return found;}}
        return null;
    }
    private static TextView action(Dialog dialog,String text){
        String label=L10n.tr(text);
        TextView view=findText(dialog.getWindow().getDecorView(),label);assertNotNull(label,view);return view;
    }
    private static void decline(MainActivity activity){action(notice(activity),"暂不同意").performClick();}
    private static void agree(MainActivity activity){
        Dialog dialog=notice(activity);action(dialog,"我已阅读并同意《隐私政策》").performClick();action(dialog,"同意并继续").performClick();
    }

    @Test public void coldLaunchWithExistingIdentityRequiresExplicitAgreementBeforeNetworking() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences identities=context.getSharedPreferences("identities",Context.MODE_PRIVATE);
        String scope="127.0.0.1:1";
        String previous=identities.getString(scope,null);
        new SecretStore(context).put(scope,"existing-device-identity");
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{
                Dialog dialog=notice(activity);
                assertFalse(((CheckBox)action(dialog,"我已阅读并同意《隐私政策》")).isChecked());
                assertFalse(action(dialog,"同意并继续").isEnabled());
                action(dialog,"同意并继续").performClick();
                assertTrue(dialog.isShowing());assertFalse(preferences.getBoolean("networkConsent",false));
                assertNull(field(activity,"signaling"));
                decline(activity);assertFalse(dialog.isShowing());assertNull(field(activity,"signaling"));
                assertNotNull(findText(activity.getWindow().getDecorView(),L10n.tr("等待隐私授权")));
            });
            scenario.onActivity(activity->assertNull(field(activity,"privacyDialog")));
        }finally{identities.edit().putString(scope,previous).commit();}
    }
    @Test public void refusalPromptsOnBackgroundReturnButNotTransientInactivity(){
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(PrivacyConsentTest::decline);
            scenario.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity->{assertNull(field(activity,"privacyDialog"));assertNull(field(activity,"signaling"));});
            for(int visit=0;visit<3;visit++){
                scenario.moveToState(Lifecycle.State.CREATED).moveToState(Lifecycle.State.RESUMED);
                scenario.onActivity(activity->{notice(activity);assertNull(field(activity,"signaling"));decline(activity);});
            }
        }
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{notice(activity);assertNull(field(activity,"signaling"));});
        }
    }
    @Test public void backgroundDismissesOldDialogAndClearsTheCheckbox(){
        Dialog[] original={null};
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{original[0]=notice(activity);action(original[0],"我已阅读并同意《隐私政策》").performClick();assertTrue(action(original[0],"同意并继续").isEnabled());});
            scenario.moveToState(Lifecycle.State.CREATED);
            assertFalse(original[0].isShowing());
            scenario.moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity->{Dialog next=notice(activity);assertNotSame(original[0],next);assertFalse(action(next,"同意并继续").isEnabled());assertNull(field(activity,"signaling"));});
        }
    }
    @Test public void agreementPersistsAndStopsAutomaticPrompts(){
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{Dialog dialog=notice(activity);agree(activity);assertTrue(preferences.getBoolean("networkConsent",false));assertFalse(dialog.isShowing());assertNotNull(field(activity,"signaling"));});
            scenario.onActivity(activity->assertNull(field(activity,"privacyDialog")));
            scenario.moveToState(Lifecycle.State.CREATED).moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity->assertNull(field(activity,"privacyDialog")));
        }
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->assertNull(field(activity,"privacyDialog")));
            scenario.moveToState(Lifecycle.State.CREATED);
            preferences.edit().putBoolean("networkConsent",false).commit();
            scenario.moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity->{notice(activity);assertNull(field(activity,"signaling"));});
        }
    }
    private static android.widget.ScrollView scrollOf(View view) {
        if (view instanceof android.widget.ScrollView) return (android.widget.ScrollView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.ScrollView found = scrollOf(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void record(String label, View sheet) {
        if (!"1".equals(InstrumentationRegistry.getArguments().getString("qlmScreenshots"))) return;
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                sheet.getWidth(), sheet.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try (var out = sheet.getContext().openFileOutput("qa-privacy-" + label + ".png", Context.MODE_PRIVATE)) {
            sheet.draw(new android.graphics.Canvas(bitmap));
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        } finally {
            bitmap.recycle();
        }
    }

    @Test public void shortWindowsKeepPolicyReadableAndBothChoicesReachable() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Dialog dialog = notice(activity);
                MobileUi ui = new MobileUi(activity);
                ViewGroup content = dialog.findViewById(android.R.id.content);
                ViewGroup sheet = (ViewGroup) content.getChildAt(0);
                android.widget.ScrollView body = scrollOf(sheet);
                assertNotNull(body);
                TextView agree = action(dialog, "同意并继续");
                TextView refuse = action(dialog, "暂不同意");
                TextView check = action(dialog, "我已阅读并同意《隐私政策》");
                assertFalse(agree.isEnabled());
                for (int[] size : new int[][] {{592, 212}, {318, 236}, {360, 650}, {640, 360}}) {
                    int width = ui.dp(size[0]), height = ui.dp(size[1]);
                    sheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    sheet.layout(0, 0, width, height);
                    record(size[0] + "x" + size[1], sheet);
                    assertTrue("正文可视区域过小 " + size[0] + " / " + body.getHeight(), body.getHeight() >= ui.dp(80));
                    assertTrue(body.canScrollVertically(1));
                    for (TextView item : new TextView[]{agree, refuse, check}) {
                        assertTrue(item.getText().toString(), item.getHeight() >= ui.dp(48));
                        assertNotNull(item.getLayout());
                        for (int i = 0; i < item.getLineCount(); i++) assertEquals(0, item.getLayout().getEllipsisCount(i));
                        android.graphics.Rect bounds = new android.graphics.Rect(0, 0, item.getWidth(), item.getHeight());
                        sheet.offsetDescendantRectToMyCoords(item, bounds);
                        boolean inside = bounds.top >= 0 && bounds.bottom <= sheet.getHeight()
                                && bounds.left >= 0 && bounds.right <= sheet.getWidth();
                        if (item == refuse) {
                            assertTrue("拒绝按钮应直接可见 " + bounds, inside);
                            for (android.view.ViewParent p = item.getParent(); p != sheet && p instanceof View; p = p.getParent()) {
                                assertFalse(p instanceof android.widget.ScrollView);
                            }
                        }
                        if (!inside) {
                            boolean reachable = false;
                            for (android.view.ViewParent p = item.getParent(); p != sheet && p instanceof View; p = p.getParent()) {
                                if (p instanceof android.widget.ScrollView && p != body
                                        && ((View) p).canScrollVertically(1)) reachable = true;
                            }
                            assertTrue("未提供可滚动的选择区 " + item.getText() + bounds, reachable);
                        }
                    }
                }
                check.performClick();
                assertTrue(agree.isEnabled());
                refuse.performClick();
                assertFalse(dialog.isShowing());
                assertFalse(preferences.getBoolean("networkConsent",false));
                assertNull(field(activity,"signaling"));
            });
        }
    }

    @Test public void offlineFormattingKeepsVisibleDestinationsWithoutClickableLinks() {
        var links = new java.util.ArrayList<String>();
        var content = PrivacyPolicyDocument.format("**标题。** 参阅[帮助](https://example.org/guide/)"
                + "和[账号](https://example.org/a/#close)。[a@example.org](mailto:a@example.org)", links);
        assertEquals("标题。 参阅帮助和账号。a@example.org", content.toString());
        assertEquals(java.util.Arrays.asList("帮助\nhttps://example.org/guide/", "账号\nhttps://example.org/a/#close"), links);
        assertEquals(0, ((android.text.Spanned) content).getSpans(0, content.length(),
                android.text.style.ClickableSpan.class).length);
        String plain = "[未完成](https://example.org  [附件](file:///local) **未闭合";
        assertEquals(plain, PrivacyPolicyDocument.format(plain, links).toString());
        assertEquals(2, links.size());
    }

    @Test public void dismissedReadNoticeCannotAuthorizeAfterwards() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Dialog dialog = notice(activity);
                action(dialog, "我已阅读并同意《隐私政策》").performClick();
                TextView button = action(dialog, "同意并继续");
                assertTrue(button.isEnabled());
                decline(activity);
                assertFalse(dialog.isShowing());
                button.performClick();
                assertFalse(preferences.getBoolean("networkConsent", false));
                assertNull(field(activity, "signaling"));
            });
        }
    }

    @Test public void languageSectionsAndParagraphsSurviveDifferentLineEndings(){
        String policy = "## 中文\n\n中文标题\n\n中文正文\n\n## English\n\nEnglish body";
        for (String newline : new String[]{"\n", "\r\n", "\r"}) {
            var document = new PrivacyPolicyDocument(policy.replace("\n", newline));
            assertTrue(document.available);
            assertEquals("中文标题\n\n中文正文", document.text);
        }
    }
    @Test public void bundledPolicyUsesAppLanguageAndMissingPolicyCannotAuthorize(){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        PrivacyPolicyDocument policy=new PrivacyPolicyDocument(context);
        boolean chinese=context.getResources().getConfiguration().getLocales().get(0).getLanguage().equals("zh");
        assertTrue("Bundled policy must be available offline",policy.available);
        assertTrue("Missing policy date in the app language",policy.text.contains(chinese?"更新日期：":"Updated:"));
        assertTrue("Missing deletion section in the app language",policy.text.contains(chinese?"查询与删除请求":"Access and deletion requests"));
        assertFalse("Policy includes another language",policy.text.contains(chinese?"Access and deletion requests":"查询与删除请求"));
        assertFalse(new PrivacyPolicyDocument(" \n").available);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{
                decline(activity);int[] accepted={0};
                Dialog missing=new PrivacyConsentDialog(activity,new MobileUi(activity),new PrivacyPolicyDocument((String)null),()->accepted[0]++);
                try{
                    missing.show();action(missing,"我已阅读并同意《隐私政策》").performClick();
                    assertFalse(action(missing,"同意并继续").isEnabled());action(missing,"同意并继续").performClick();
                    assertEquals(0,accepted[0]);assertFalse(preferences.getBoolean("networkConsent",false));assertNull(field(activity,"signaling"));
                    action(missing,"暂不同意").performClick();assertFalse(missing.isShowing());
                }finally{missing.dismiss();}
            });
        }
    }
}
