package org.lsposed.spoof.tester;

public class TestItem {
    public final String key;
    public final String title;
    public final String description;
    public String value;
    public String status;
    public int statusColor;

    public TestItem(String key, String title, String description) {
        this.key = key;
        this.title = title;
        this.description = description;
        this.value = "Pending...";
        this.status = "PENDING";
        this.statusColor = 0xFF8B949E;
    }

    public void update(String val, String stat, int color) {
        this.value = val != null ? val : "<null>";
        this.status = stat;
        this.statusColor = color;
    }
}
