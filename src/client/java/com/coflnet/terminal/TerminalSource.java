package com.coflnet.terminal;

import java.util.List;

interface TerminalSource {
    void tick(String selectedId);
    void refresh();
    TerminalFeed.Snapshot snapshot();
    List<TerminalFeed.Point> history(String id);
    String historySource(String id);
}
