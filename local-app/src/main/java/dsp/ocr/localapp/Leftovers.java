package dsp.ocr.localapp;

import java.util.ArrayList;
import java.util.List;

/**
 * What the run has created in AWS and not yet deleted, in the order it was created (design D5). Every failure message
 * lists it. The shared bucket and the shared input queue are never in it: only the cleanup script deletes them.
 */
final class Leftovers {
    private final List<String> items = new ArrayList<>();

    void add(String item) {
        items.add(item);
    }

    void remove(String item) {
        items.remove(item);
    }

    List<String> items() {
        return List.copyOf(items);
    }
}
