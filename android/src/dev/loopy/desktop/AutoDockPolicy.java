package dev.loopy.desktop;

/** Device descriptors may change during capture; only a real dock transition changes display intent. */
final class AutoDockPolicy {
    enum Transition { NONE, ENTER, LEAVE }
    private boolean observed, docked;

    Transition observe(ModePolicy.Choice choice, boolean keyboard, boolean pointer) {
        boolean current = keyboard || pointer;
        boolean changed = !observed || current != docked;
        observed = true;
        docked = current;
        if (choice != ModePolicy.Choice.AUTO || !changed) return Transition.NONE;
        return current ? Transition.ENTER : Transition.LEAVE;
    }
}
