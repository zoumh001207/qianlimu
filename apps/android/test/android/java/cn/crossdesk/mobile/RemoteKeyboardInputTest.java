package cn.crossdesk.mobile;

import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** 直接驱动系统输入连接，所有提交都只送到本地记录器。 */
@RunWith(AndroidJUnit4.class)
public class RemoteKeyboardInputTest {
    private static final class Recorder implements RemoteKeyboardInput.Sender {
        final List<String> events = new ArrayList<>();
        final RemoteKeyboardInput editor;
        final EditorInfo info = new EditorInfo();
        final InputConnection input;
        boolean accept = true;

        Recorder() {
            editor = new RemoteKeyboardInput(InstrumentationRegistry.getInstrumentation().getTargetContext(), this);
            editor.start();
            assertTrue("编辑框获得输入焦点", editor.isAcceptingInput());
            input = editor.onCreateInputConnection(info);
            assertNotNull(input);
        }

        @Override public boolean edit(int deletions, String text) {
            events.add(deletions + "/" + text);
            return accept;
        }

        @Override public void key(int code) {
            events.add("key/" + code);
        }

        void expect(String... expected) {
            assertEquals(java.util.Arrays.asList(expected), events);
        }
    }

    private static void run(Consumer<Recorder> test) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Recorder record = new Recorder();
            try { test.accept(record); }
            finally { record.editor.stop(); }
        });
    }

    @Test public void preservesRepeatedEnterAndFollowingTextInOneBatch() {
        run(record -> {
            var ime = record.input;
            ime.beginBatchEdit();
            assertTrue(ime.setComposingText("qian", 1));
            assertTrue(ime.commitText("千", 1));
            assertTrue(ime.performEditorAction(EditorInfo.IME_ACTION_DONE));
            assertTrue(ime.performEditorAction(EditorInfo.IME_ACTION_DONE));
            assertTrue(ime.commitText("里目", 1));
            record.expect();
            ime.endBatchEdit();
            assertTrue(record.editor.prepareShortcut());
            record.expect("0/千", "key/13", "key/13", "0/里目");
        });
    }

    @Test public void enterAndEmptyLineBackspaceRetainTheirOrder() {
        run(record -> {
            var ime = record.input;
            ime.beginBatchEdit();
            assertTrue(ime.commitText("1", 1));
            assertTrue(ime.performEditorAction(EditorInfo.IME_ACTION_DONE));
            assertTrue(ime.deleteSurroundingTextInCodePoints(1, 0));
            assertTrue(ime.commitText("2", 1));
            ime.endBatchEdit();
            record.editor.finishInputContext();
            record.expect("0/1", "key/13", "key/8", "0/2");
        });
    }

    @Test public void discardsUnconfirmedCompositionAndRejectsDelayedEdits() {
        run(record -> {
            var ime = record.input;
            assertTrue(ime.commitText("已确认", 1));
            assertTrue(ime.setComposingText("houxuan", 1));
            assertTrue(record.editor.hasPendingComposition());
            record.editor.pause();
            record.expect("0/已确认");
            assertEquals(0, record.editor.length());
            record.editor.start();
            var next = record.editor.onCreateInputConnection(new EditorInfo());
            assertNotNull(next);
            assertFalse(ime.commitText("旧候选", 1));
            assertFalse(ime.performEditorAction(EditorInfo.IME_ACTION_DONE));
            assertFalse(ime.deleteSurroundingText(1, 0));
            assertTrue(next.commitText("新的内容", 1));
            record.editor.stop();
            record.expect("0/已确认", "0/新的内容");
        });
    }

    @Test public void rejectedTextDoesNotSendTrailingEnterOrPasteAsActions() {
        run(record -> {
            record.accept = false;
            assertTrue(record.input.commitText("第一行\n第二行", 1));
            assertTrue(record.input.performEditorAction(EditorInfo.IME_ACTION_DONE));
            assertFalse(record.editor.prepareShortcut());
            record.expect("0/第一行\n第二行");
            assertEquals(0, record.editor.length());
        });
    }

    @Test public void postedEditsRespectNestedBatchesAndCommitOnlyConfirmedText() {
        var runner = InstrumentationRegistry.getInstrumentation();
        Recorder[] reference = new Recorder[1];
        try {
            runner.runOnMainSync(() -> {
                var record = reference[0] = new Recorder();
                var ime = record.input;
                ime.beginBatchEdit();
                ime.beginBatchEdit();
                assertTrue(ime.commitText("首行", 1));
                assertTrue(ime.performEditorAction(EditorInfo.IME_ACTION_DONE));
                assertTrue(ime.commitText("已提交", 1));
                assertTrue(ime.setComposingText("ci", 1));
                ime.endBatchEdit();
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                reference[0].expect();
                reference[0].input.endBatchEdit();
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                var record = reference[0];
                record.expect("0/首行", "key/13", "0/已提交");
                assertTrue(record.editor.hasPendingComposition());
                assertTrue(record.input.commitText("词", 1));
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                var record = reference[0];
                record.editor.stop();
                record.editor.stop();
                record.expect("0/首行", "key/13", "0/已提交", "0/词");
            });
        } finally {
            if (reference[0] != null) runner.runOnMainSync(reference[0].editor::stop);
        }
    }

    @Test public void pastedLinesStayTextAndCorrectionsReplaceOneDisplayedCharacter() {
        var runner = InstrumentationRegistry.getInstrumentation();
        Recorder[] reference = new Recorder[1];
        try {
            runner.runOnMainSync(() -> {
                var record = reference[0] = new Recorder();
                assertTrue(record.input.commitText("甲👩🏽‍💻", 1));
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                var record = reference[0];
                record.expect("0/甲👩🏽‍💻");
                assertTrue(record.input.setSelection(1, record.editor.length()));
                assertTrue(record.input.commitText("乙", 1));
                assertTrue(record.input.performEditorAction(EditorInfo.IME_ACTION_DONE));
                assertTrue(record.input.commitText("A\nB", 1));
            });
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                var record = reference[0];
                record.expect("0/甲👩🏽‍💻", "1/乙", "key/13", "0/A\nB");
                assertEquals(0, record.editor.length());
                assertFalse(record.input.commitText("旧输入", 1));
            });
        } finally {
            if (reference[0] != null) runner.runOnMainSync(reference[0].editor::stop);
        }
    }

    @Test public void remoteEditorDoesNotRequestLearningOrPersistence() {
        run(record -> {
            assertTrue((record.info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0);
            assertFalse(record.editor.isSaveEnabled());
            assertEquals(android.view.View.IMPORTANT_FOR_AUTOFILL_NO, record.editor.getImportantForAutofill());
            if (android.os.Build.VERSION.SDK_INT >= 30)
                assertEquals(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO, record.editor.getImportantForContentCapture());
        });
    }
}
