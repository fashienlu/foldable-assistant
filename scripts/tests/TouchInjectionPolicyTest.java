package com.bliss.headless;

public final class TouchInjectionPolicyTest {
    public static void main(String[] args) {
        if (TouchInjectionPolicy.mode(true) != 1) throw new AssertionError("MOVE must not wait for app completion");
        if (TouchInjectionPolicy.mode(false) != 2) throw new AssertionError("Transitions must wait for completion");
        System.out.println("TouchInjectionPolicy: 2 checks passed");
    }
}
