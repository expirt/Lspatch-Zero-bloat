package org.lsposed.spoof.tester;

import java.util.ArrayList;
import java.util.List;

public class TestCategory {
    public final String id;
    public final String title;
    public final String subtitle;
    public final List<TestItem> items = new ArrayList<>();

    public TestCategory(String id, String title, String subtitle) {
        this.id = id;
        this.title = title;
        this.subtitle = subtitle;
    }

    public TestItem addItem(String key, String title, String description) {
        TestItem item = new TestItem(key, title, description);
        items.add(item);
        return item;
    }
}
