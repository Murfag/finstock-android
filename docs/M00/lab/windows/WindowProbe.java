package io.finstock.windowprobe;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Base64;
import android.util.Xml;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.StringWriter;
import org.xmlpull.v1.XmlSerializer;

/** Read the test app's foreground and dropdown windows on the offline AVD. */
public final class WindowProbe extends Instrumentation {
    private int remaining = 650;

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            UiAutomation ui = getUiAutomation();
            AccessibilityServiceInfo info = ui.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                       | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(info);
            Thread.sleep(250);
            StringWriter out = new StringWriter();
            XmlSerializer xml = Xml.newSerializer();
            xml.setOutput(out);
            xml.startTag(null, "hierarchy");
            for (AccessibilityWindowInfo w : ui.getWindows()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null && "com.finperssaver".contentEquals(str(root.getPackageName()))) {
                    visit(root, xml, 0);
                }
            }
            xml.endTag(null, "hierarchy");
            xml.flush();
            result.putString("tree64", Base64.encodeToString(out.toString().getBytes("UTF-8"), Base64.NO_WRAP));
            finish(-1, result);
        } catch (Exception e) {
            result.putString("failure", e.getClass().getSimpleName());
            finish(0, result);
        }
    }

    private static String str(CharSequence s) { return s == null ? "" : s.toString(); }

    private void visit(AccessibilityNodeInfo node, XmlSerializer xml, int depth) throws Exception {
        if (depth > 55 || remaining-- <= 0) return;
        if (node.isVisibleToUser() && !node.isPassword() && "com.finperssaver".equals(str(node.getPackageName()))) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            xml.startTag(null, "node");
            xml.attribute(null, "package", "com.finperssaver");
            xml.attribute(null, "text", str(node.getText()));
            xml.attribute(null, "content-desc", str(node.getContentDescription()));
            xml.attribute(null, "class", str(node.getClassName()));
            xml.attribute(null, "resource-id", str(node.getViewIdResourceName()));
            xml.attribute(null, "bounds", r.toShortString());
            xml.attribute(null, "enabled", Boolean.toString(node.isEnabled()));
            xml.attribute(null, "clickable", Boolean.toString(node.isClickable()));
            xml.attribute(null, "scrollable", Boolean.toString(node.isScrollable()));
            xml.endTag(null, "node");
        }
        for (int i=0; i<node.getChildCount() && remaining>0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) visit(child, xml, depth+1);
        }
    }
}
