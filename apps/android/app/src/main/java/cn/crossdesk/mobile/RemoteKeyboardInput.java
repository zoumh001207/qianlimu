package cn.crossdesk.mobile;

import android.content.Context;
import android.icu.text.BreakIterator;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** A real editor keeps IME candidates, corrections and dictation local until committed. */
@android.annotation.SuppressLint("ViewConstructor")
final class RemoteKeyboardInput extends EditText {
    interface Sender {
        boolean edit(int deletions, String text);
        void key(int code);
    }
    private final Sender sender;
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private String sent = "";
    private String committed = "";
    // 输入法的一次批量更新可能跨越多次回车。逐段保存按键前的文字，避免把下一行写到上一行。
    private record Boundary(String text, int key, int count) {}
    private final ArrayDeque<Boundary> pending = new ArrayDeque<>();
    private boolean accepting, resetting;
    private int batches, generation;
    private final Runnable synchronize = this::flush;
    private void flush() {
        if (!accepting || batches > 0) return;
        boolean submitted = !pending.isEmpty() && pending.getLast().key() == 13;
        if (!finishEdit()) return;
        if ((submitted && sent.isEmpty()) || sent.length() > 2048 || sent.indexOf('\n') >= 0) resetContext();
    }

    RemoteKeyboardInput(Context context, Sender sender) {
        super(context);this.sender=sender;
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NONE);
        setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 30)
            setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        setCursorVisible(false);setBackground(null);setPadding(0,0,0,0);setAlpha(0);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            public void onTextChanged(CharSequence s,int start,int before,int count) { }
            public void afterTextChanged(Editable value) { schedule(); }
        });
    }
    void start() {
        if (!requestFocus() || accepting) return;
        accepting = true;
        // Android can still serve the connection invalidated by pause(), even
        // when the editor has lost and regained focus in the meantime.
        getContext().getSystemService(InputMethodManager.class).restartInput(this);
    }
    // Keep focus while replacing the IME, but reject its late edits without
    // restarting it. A restart here can show it again after the controlled hide.
    void pause() {
        if (accepting) {
            accepting = false;
            finishEdit();
        }
        resetContext();
    }
    void stop() { pause();clearFocus(); }
    boolean isAcceptingInput() { return accepting; }
    boolean hasPendingComposition() { return batches>0||composing(); }
    boolean prepareShortcut() {
        if (!accepting || !finishEdit()) return false;
        resetContext();
        return true;
    }
    void finishInputContext() {
        if (accepting) finishEdit();
        resetContext();
    }
    private void resetContext() {
        generation++;batches=0;main.removeCallbacks(synchronize);
        pending.clear();
        sent = "";
        clearBuffer();
        if(accepting&&hasFocus())getContext().getSystemService(InputMethodManager.class).restartInput(this);
    }
    private void clearBuffer() {
        // 原地清空，避免 setText 隐式重启输入法，打断同批后面的编辑。
        resetting = true;
        committed = "";
        BaseInputConnection.removeComposingSpans(getText());
        getText().clear();
        setSelection(0);
        resetting = false;
    }
    private void schedule() { if(!resetting&&accepting){main.removeCallbacks(synchronize);main.post(synchronize);} }
    private boolean composing() { return BaseInputConnection.getComposingSpanStart(getText())>=0; }
    private boolean afterImeEdit(boolean applied) {
        // Another composition can start in the same batch, before the posted flush.
        if (applied) {
            if (!composing()) committed = getText().toString();
            schedule();
        }
        return applied;
    }
    private static List<String> characters(String text) {
        BreakIterator iterator=BreakIterator.getCharacterInstance();iterator.setText(text);
        List<String> result=new ArrayList<>();int start=iterator.first();
        for(int end=iterator.next();end!=BreakIterator.DONE;start=end,end=iterator.next())result.add(text.substring(start,end));
        return result;
    }
    private boolean finishEdit() {
        if (resetting) return false;
        while (!pending.isEmpty()) {
            Boundary command = pending.removeFirst();
            // 文本未送达时，不能把后续回车提交给远端的旧内容。
            if (!sendChanges(command.text())) return false;
            for (int i = 0; i < command.count(); ++i) sender.key(command.key());
            sent = "";
        }
        Editable value = getText();
        int markedStart = BaseInputConnection.getComposingSpanStart(value);
        boolean complete = batches == 0 && markedStart < 0;
        if (complete) {
            committed = value.toString();
        } else if (batches == 0 && markedStart > committed.length()) {
            // An IME can confirm a prefix by shrinking its composing region.
            // Re-marking an earlier word must preserve the already committed tail.
            String prefix = value.subSequence(0, markedStart).toString();
            if (prefix.startsWith(committed)) committed = prefix;
        }
        return sendChanges(committed) && complete;
    }
    private boolean sendChanges(String current) {
        if (current.equals(sent)) return true;
        List<String> old=characters(sent),next=characters(current);int prefix=0,offset=0;
        while(prefix<old.size()&&prefix<next.size()&&old.get(prefix).equals(next.get(prefix))){offset+=next.get(prefix).length();prefix++;}
        if(!sender.edit(old.size()-prefix,current.substring(offset))){resetContext();return false;}
        sent=current;
        return true;
    }

    private void queueKey(int code, int count) {
        if (!accepting) return;
        pending.addLast(new Boundary(getText().toString(), code, Math.min(count, 2048)));
        if (length() != 0) clearBuffer();
        else committed = "";
        schedule();
    }
    @Override public boolean onKeyDown(int code,KeyEvent event) {
        if(accepting&&code==KeyEvent.KEYCODE_ENTER){queueKey(13, 1);return true;}
        if(accepting&&code==KeyEvent.KEYCODE_DEL&&length()==0){queueKey(8, 1);return true;}
        return super.onKeyDown(code,event);
    }
    @Override public boolean onKeyUp(int code,KeyEvent event) {
        if(accepting&&(code==KeyEvent.KEYCODE_ENTER||code==KeyEvent.KEYCODE_DEL))return true;
        return super.onKeyUp(code,event);
    }
    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        InputConnection base=super.onCreateInputConnection(info);if(base==null)return null;
        int revision=++generation;batches=0;
        return new InputConnectionWrapper(base,false) {
            private boolean active(){return accepting&&generation==revision;}
            @Override public boolean beginBatchEdit(){if(!active())return false;batches++;return super.beginBatchEdit();}
            @Override public boolean endBatchEdit(){if(!active())return false;boolean result=super.endBatchEdit();batches=Math.max(0,batches-1);schedule();return result;}
            @Override public boolean setComposingText(CharSequence text,int cursor) {
                return active() && afterImeEdit(super.setComposingText(text,cursor));
            }
            @Override public boolean setComposingRegion(int start,int end) {
                return active() && afterImeEdit(super.setComposingRegion(start,end));
            }
            @Override public boolean commitText(CharSequence text,int cursor) {
                return active() && afterImeEdit(super.commitText(text,cursor));
            }
            @Override public boolean finishComposingText() {
                return active() && afterImeEdit(super.finishComposingText());
            }
            @Override public boolean deleteSurroundingText(int before,int after){
                if(!active())return false;
                if(length()==0&&before>0&&after==0){queueKey(8, before);return true;}
                return afterImeEdit(super.deleteSurroundingText(before,after));
            }
            @Override public boolean deleteSurroundingTextInCodePoints(int before,int after){
                if(!active())return false;
                if(length()==0&&before>0&&after==0){queueKey(8, before);return true;}
                return afterImeEdit(super.deleteSurroundingTextInCodePoints(before,after));
            }
            @Override public boolean performEditorAction(int action){if(!active())return false;queueKey(13, 1);return true;}
            @Override public boolean sendKeyEvent(KeyEvent event){return active()&&super.sendKeyEvent(event);}
            @Override public boolean setSelection(int start,int end){return active()&&super.setSelection(start,end);}
            @Override public void closeConnection(){if(active())super.closeConnection();}
            @android.annotation.SuppressLint("NewApi") // Framework calls these overloads only on API 33+.
            @Override public boolean commitText(CharSequence text,int cursor,android.view.inputmethod.TextAttribute attributes){
                return active() && afterImeEdit(super.commitText(text,cursor,attributes));
            }
            @android.annotation.SuppressLint("NewApi") // Framework calls these overloads only on API 33+.
            @Override public boolean setComposingText(CharSequence text,int cursor,android.view.inputmethod.TextAttribute attributes){
                return active() && afterImeEdit(super.setComposingText(text,cursor,attributes));
            }
            @android.annotation.SuppressLint("NewApi") // Framework calls these overloads only on API 33+.
            @Override public boolean setComposingRegion(int start,int end,android.view.inputmethod.TextAttribute attributes) {
                return active() && afterImeEdit(super.setComposingRegion(start,end,attributes));
            }
            @android.annotation.SuppressLint("NewApi") // Framework calls this overload only on API 34+.
            @Override public boolean replaceText(int start,int end,CharSequence text,int cursor,android.view.inputmethod.TextAttribute attributes){
                return active() && afterImeEdit(super.replaceText(start,end,text,cursor,attributes));
            }
        };
    }
}
