/*
 * Tooltip audit: opens Unmix Images, Reference Spectra, Run History and the Python console,
 * visits every tab and titled pane, and lists each input control with its tooltip.
 * FAIL lines: a control with no tooltip, or a tooltip longer than MAX_CHARS.
 * Read-only text areas and tool bars are exempt (they display text; a tooltip would cover it).
 *
 * Run in a QuPath with this extension and an image open (a project is needed for the
 * project-image list), for example through the MCP driver's qupath_run_groovy.
 * Returns the report as text; the last line is "PASS" or "FAIL <count>".
 */
import javafx.scene.control.*
import javafx.stage.*

int MAX_CHARS = 100
def cl = Thread.currentThread().getContextClassLoader()
def stageOf = { String t -> fx { Window.windows.find { it instanceof Stage && it.showing && it.title == t } } }
fx { Class.forName("qupath.ext.unmixing.ui.UnmixImagesDialog", true, cl).show(qupath) }
fx { Class.forName("qupath.ext.unmixing.ui.ReferenceSpectraWindow", true, cl).show(qupath) }
fx { Class.forName("qupath.ext.unmixing.ui.RunHistoryWindow", true, cl).show(qupath) }
fx { Class.forName("qupath.ext.unmixing.ui.PythonConsoleWindow", true, cl).getInstance().show() }
sleep 3000

def tipOf = { n ->
    if (n instanceof Control && n.tooltip != null) return n.tooltip.text
    def p = n.parent
    for (int i = 0; i < 2 && p != null; i++) { // buttons wrapped so their tooltip shows while disabled
        def t = p.properties?.values()?.find { it instanceof Tooltip }
        if (t != null) return t.text
        p = p.parent
    }
    return null
}
def skip = { n ->
    !(n instanceof Control) || n instanceof Label || n instanceof ScrollPane || n instanceof ScrollBar ||
        n instanceof TitledPane || n instanceof TabPane || n instanceof SplitPane || n instanceof ProgressBar ||
        n instanceof ListCell || n instanceof TableCell || n instanceof TableRow || n instanceof Separator ||
        n instanceof ToolBar || (n instanceof TextArea && !n.editable) ||
        n.getClass().simpleName.contains("Skin") || n.parent instanceof Spinner ||
        n.parent instanceof ComboBoxBase || n.styleClass.contains("arrow-button") ||
        // controls inside table rows: the table's own tooltip covers them
        n.parent instanceof TableCell || (n.parent != null && n.parent.parent instanceof TableCell)
}
def out = []
int fails = 0
for (t in ["Unmix Images", "Reference Spectra", "Unmixing Run History", "Spectral Unmixing Python Console"]) {
    def w = stageOf(t)
    if (w == null) { out << "FAIL window not open: " + t; fails++; continue }
    out << "== " + t
    def seen = new LinkedHashSet()
    fx {
        def tabPanes = w.scene.root.lookupAll(".tab-pane").findAll { it instanceof TabPane }
        def passes = [null]
        tabPanes.each { tp -> tp.tabs.each { tab -> passes << tab } }
        for (pass in passes) {
            if (pass != null) pass.tabPane.selectionModel.select(pass)
            2.times {
                w.scene.root.lookupAll(".titled-pane").each { it.expanded = true }
                w.scene.root.applyCss(); w.scene.root.layout()
            }
            w.scene.root.lookupAll("*").each { n ->
                if (skip(n) || !seen.add(n)) return
                def name = n.getClass().simpleName + " '" + (n instanceof Labeled ? n.text : (n.accessibleText ?: (n instanceof TextInputControl || n instanceof ComboBoxBase ? n.promptText : null) ?: n.id ?: "")) + "'"
                def tip = tipOf(n)
                if (tip == null || tip.isBlank()) { out << "FAIL no tooltip: " + name; fails++ }
                else if (tip.length() > MAX_CHARS) { out << "FAIL " + tip.length() + " chars: " + name + ": " + tip; fails++ }
                else out << "ok   " + name + ": " + tip
            }
        }
        tabPanes.each { tp -> tp.tabs.each { tab ->
            if (tab.tooltip == null) { out << "FAIL no tooltip: Tab '" + tab.text + "'"; fails++ }
        } }
    }
}
out << (fails == 0 ? "PASS" : "FAIL " + fails)
out.join("\n")
