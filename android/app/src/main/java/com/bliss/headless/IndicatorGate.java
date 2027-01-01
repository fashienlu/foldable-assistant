package com.bliss.headless;

/** Main-thread state. Permission and visibility never change relay ownership. */
final class IndicatorGate {
    enum Change { START, STOP, NONE }
    boolean active;
    private boolean sampling;
    private int generation;

    Change update(boolean relay,boolean allowed) {
        active=relay;
        boolean next=relay && allowed;
        if (next==sampling) return Change.NONE;
        generation++;
        sampling=next;
        return next ? Change.START : Change.STOP;
    }
    int token(){ return generation; }
    boolean accepts(int token){ return sampling && generation==token; }
}
