package dev.loopy.desktop;

/** The shell constructor and focus-only Binder request share this exact API36 ABI guard. */
public final class AndroidInsideWindowTransactionTests {
    public static void main(String[] args) {
        if (!AndroidInsideFocus.transactionCodesValid(24, 3)
            || AndroidInsideFocus.transactionCodesValid(26, 3)
            || AndroidInsideFocus.transactionCodesValid(24, 4)
            || AndroidInsideFocus.transactionCodesValid(0, 3)
            || AndroidInsideFocus.transactionCodesValid(24, 0))
            throw new AssertionError("window-transaction-contract");
        System.out.println("AndroidInsideWindowTransactionTests 5 assertions");
    }
}
