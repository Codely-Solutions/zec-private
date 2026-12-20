package zec.uibridge;
import android.app.*;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.*;
import android.graphics.Rect;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

public final class Bridge extends Instrumentation {
 private static final String TARGET="com.personal.zecprivate.foss.debug";
 private boolean running=true;
 private boolean readingDetails=false;
 @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
 @Override public void onStart() {
  try {
   if(!TARGET.equals(getTargetContext().getPackageName()))throw new SecurityException();
   getTargetContext().startActivity(getTargetContext().getPackageManager().getLaunchIntentForPackage(getTargetContext().getPackageName()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
   try(ServerSocket server=new ServerSocket()) {
    server.bind(new InetSocketAddress("127.0.0.1",8777)); server.setSoTimeout(2000);
    long deadline=SystemClock.elapsedRealtime()+1000000;
    while(running && SystemClock.elapsedRealtime()<deadline) {
     try(Socket socket=server.accept()) {
      socket.setSoTimeout(10000);
      BufferedReader in=new BufferedReader(new InputStreamReader(socket.getInputStream(),"UTF-8"));
      String line=in.readLine(); if(line==null || line.length()>8192) continue;
      JSONObject response;
      try { response=execute(new JSONObject(line)); }
      catch(Exception e) { response=new JSONObject().put("error",e.getClass().getSimpleName()); }
      BufferedWriter out=new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(),"UTF-8"));out.write(response.toString()+"\n");out.flush();
     } catch(SocketTimeoutException ignored) { }
    }
   }
   finish(Activity.RESULT_OK,new Bundle());
  } catch(Exception e) { Bundle b=new Bundle();b.putString("stream",e.getClass().getSimpleName());finish(Activity.RESULT_CANCELED,b); }
 }
 private List<AccessibilityNodeInfo> nodes() {
  List<AccessibilityNodeInfo> all=new ArrayList<>(); AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
  if(root!=null && !TARGET.contentEquals(root.getPackageName()))throw new SecurityException();
  if(root!=null) collect(root,all);return all;
 }
 private void collect(AccessibilityNodeInfo node,List<AccessibilityNodeInfo> all) {
  if(all.size()>600) return;all.add(node);
  for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo child=node.getChild(i);if(child!=null)collect(child,all);}
 }
 private String text(AccessibilityNodeInfo n) { return n.getText()!=null?n.getText().toString():(n.getContentDescription()!=null?n.getContentDescription().toString():""); }
 private JSONObject snapshot() throws Exception {
  JSONObject state=readSnapshot();
  JSONArray data=state.getJSONArray("nodes");
  if(data.length()<=1) {
   // A partial Compose hierarchy can contain one unrelated label during a transition.
   if(!readingDetails) {
    if(Build.VERSION.SDK_INT>=34) getUiAutomation().clearCache();
    return readSnapshot();
   }
   UiAutomation ui=getUiAutomation();
   AccessibilityServiceInfo service=ui.getServiceInfo();
   int original=service.flags;
   try {
    // Requery the active target window with intermediate layout nodes included.
    service.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
    ui.setServiceInfo(service);
    if(Build.VERSION.SDK_INT>=34) ui.clearCache();
    AccessibilityNodeInfo root=ui.getRootInActiveWindow();
    if(root!=null && !TARGET.contentEquals(root.getPackageName())) throw new SecurityException();
    if(root!=null) root.refresh();
    return readSnapshot(true);
   } finally {
    service.flags=original;
    ui.setServiceInfo(service);
   }
  }
  return state;
 }
 private JSONObject readSnapshot() throws Exception { return readSnapshot(false); }
 private JSONObject readSnapshot(boolean visibleOnly) throws Exception {
  JSONArray data=new JSONArray();
  for(AccessibilityNodeInfo n:nodes()) {
   if(visibleOnly && !n.isVisibleToUser()) continue;
   Rect b=new Rect();n.getBoundsInScreen(b);
   if(!text(n).isEmpty() || n.isClickable() || n.isEditable()) data.put(new JSONObject().put("text",text(n)).put("id",n.getViewIdResourceName()).put("bounds",b.flattenToString()).put("clickable",n.isClickable()).put("enabled",n.isEnabled()).put("editable",n.isEditable()).put("checked",n.isChecked()).put("package",String.valueOf(n.getPackageName())));
  }
  JSONObject result=new JSONObject().put("nodes",data);
  if(Build.VERSION.SDK_INT>=30) {
   for(int i=0;i<data.length();i++) {
    if(!"Quote details".equalsIgnoreCase(data.getJSONObject(i).getString("text")))continue;
    AccessibilityNodeInfo button=clickTarget("Quote details");
    if(button!=null) {
     String description=String.valueOf(button.getStateDescription());
     if("Expanded".equals(description) || "Collapsed".equals(description))
      result.put("quoteExpanded","Expanded".equals(description));
    }
    break;
   }
  }
  return result;
 }
 private boolean acceptance(AccessibilityNodeInfo n) {
  String label=text(n).toLowerCase(java.util.Locale.ROOT);
  if(label.contains("confirm") || label.contains("accept"))return true;
  for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo child=n.getChild(i);if(child!=null && acceptance(child))return true;}
  return false;
 }
 private void tap(int x,int y) {
  long t=SystemClock.uptimeMillis();
  MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,x,y,0);down.setSource(InputDevice.SOURCE_TOUCHSCREEN);if(!getUiAutomation().injectInputEvent(down,true))throw new IllegalStateException();down.recycle();
  SystemClock.sleep(70);MotionEvent up=MotionEvent.obtain(t,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,x,y,0);up.setSource(InputDevice.SOURCE_TOUCHSCREEN);if(!getUiAutomation().injectInputEvent(up,true))throw new IllegalStateException();up.recycle();
 }
 private AccessibilityNodeInfo visibleText(String wanted) {
  for (AccessibilityNodeInfo node : nodes()) {
   if (node.isVisibleToUser() && text(node).equalsIgnoreCase(wanted)) return node;
  }
  return null;
 }
 private AccessibilityNodeInfo clickTarget(String wanted) {
  AccessibilityNodeInfo node = visibleText(wanted);
  while (node != null && !node.isClickable()) node = node.getParent();
  return node;
 }
 private void selectTorOption(String option) {
  if (!option.equals("Enable") && !option.equals("Disable")) throw new IllegalArgumentException();
  AccessibilityNodeInfo target = visibleText(option);
  // Compose removes ACTION_CLICK from a checked radio. Stop at that row, never a clickable ancestor.
  while (target != null && !target.isClickable() && !target.isCheckable()) target = target.getParent();
  if (target == null || !target.isVisibleToUser() || !target.isEnabled() || acceptance(target))
   throw new IllegalStateException();
  if (target.isCheckable() && target.isChecked()) return;
  if (!target.isClickable() || !target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
   throw new IllegalStateException();
 }
 private JSONObject execute(JSONObject c) throws Exception {
  String action=c.getString("action");
  if(!action.equals("snapshot") && !action.equals("scroll")) readingDetails=false;
  if(!action.equals("finish") && !action.equals("snapshot") && nodes().isEmpty())throw new SecurityException();
  if(action.equals("finish")){running=false;return new JSONObject().put("finished",true);}
  if(action.equals("inspect_tor_save") || action.equals("select_tor_setting")) {
   if (visibleText("Tor Protection") == null) throw new IllegalStateException();
   AccessibilityNodeInfo save = clickTarget("Save changes");
   if (save == null || acceptance(save)) throw new IllegalStateException();
   if (action.equals("inspect_tor_save")) return snapshot().put("torSaveEnabled", save.isEnabled());
   selectTorOption(c.getString("text"));
  } else if(action.equals("click_text")) {
   String wanted=c.getString("text"); if(wanted.toLowerCase(java.util.Locale.ROOT).contains("confirm") || wanted.toLowerCase(java.util.Locale.ROOT).contains("accept"))throw new IllegalArgumentException("Accepting quotes forbidden");
   AccessibilityNodeInfo found=clickTarget(wanted);
   if(found==null || !found.isEnabled() || acceptance(found))throw new IllegalArgumentException("Control disabled");
   if("Quote details".equalsIgnoreCase(wanted)) {
    // The animated sheet can move between a coordinate lookup and a tap.
    if(visibleText("Review Quote")==null && visibleText("Confirm")==null && visibleText("Swap anyway")==null)
     throw new IllegalStateException();
    boolean expanded=Build.VERSION.SDK_INT>=30 && "Expanded".contentEquals(String.valueOf(found.getStateDescription()));
    if(!expanded && !found.performAction(AccessibilityNodeInfo.ACTION_CLICK))throw new IllegalStateException();
    readingDetails=true;
   } else {
    Rect b=new Rect();found.getBoundsInScreen(b);tap(b.centerX(),b.centerY());
   }
  } else if(action.equals("set_text")) {
   int index=c.optInt("index",0);String value=c.getString("value");if(!value.matches("[A-Za-z0-9._]{1,160}"))throw new IllegalArgumentException();
   List<AccessibilityNodeInfo> editable=new ArrayList<>();for(AccessibilityNodeInfo n:nodes())if(n.isEditable())editable.add(n);
   Bundle args=new Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
   if(!editable.get(index).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))throw new IllegalStateException();
  } else if(action.equals("back"))sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
  else if(action.equals("swipe")) {
   int x=c.getInt("x"),y1=c.getInt("y1"),y2=c.getInt("y2");
   if(x<0 || x>1080 || y1<0 || y2>1920 || y2-y1<300)throw new SecurityException();
   List<AccessibilityNodeInfo> current=nodes();int titleTop=-1,acceptTop=1920;
   for(AccessibilityNodeInfo n:current){Rect b=new Rect();n.getBoundsInScreen(b);if(text(n).equalsIgnoreCase("Review Quote"))titleTop=b.top;if(text(n).toLowerCase(java.util.Locale.ROOT).contains("confirm")){AccessibilityNodeInfo control=n;while(control.getParent()!=null && !control.isClickable())control=control.getParent();Rect controlBounds=new Rect();control.getBoundsInScreen(controlBounds);acceptTop=Math.min(acceptTop,controlBounds.top);}}
   if(titleTop<0 || y1>=titleTop || y2>=acceptTop-20)throw new SecurityException();
   long t=SystemClock.uptimeMillis();
   for(int i=0;i<=25;i++){int mode=i==0?MotionEvent.ACTION_DOWN:(i==25?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE);MotionEvent event=MotionEvent.obtain(t,SystemClock.uptimeMillis(),mode,x,y1+(y2-y1)*i/25,0);event.setSource(InputDevice.SOURCE_TOUCHSCREEN);if(!getUiAutomation().injectInputEvent(event,true))throw new IllegalStateException();event.recycle();SystemClock.sleep(20);}
  } else if(action.equals("scroll")) {
   boolean done=false;
   AccessibilityNodeInfo details=visibleText("Quote details");
   if(details!=null) {
    // A scrollable sheet can contain the actual quote column. Prefer its nearest scroll parent.
    while(details!=null && !details.isScrollable()) details=details.getParent();
    if(details!=null) done=details.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
   } else {
    for(AccessibilityNodeInfo n:nodes())if(n.isScrollable()){done=n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);if(done)break;}
   }
   if(!done)throw new IllegalStateException();
  } else if(!action.equals("snapshot"))throw new IllegalArgumentException("Unsupported action");
  SystemClock.sleep(700);
  if(Build.VERSION.SDK_INT>=34 && (action.equals("scroll") ||
      (action.equals("click_text") && c.optString("text").equalsIgnoreCase("Quote details"))))
   getUiAutomation().clearCache();
  return snapshot();
 }
}
