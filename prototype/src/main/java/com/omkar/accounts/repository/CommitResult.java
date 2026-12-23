package com.omkar.accounts.repository;

public record CommitResult(
        byte[] accountId,
        boolean replayed
) {
    public static CommitResult created(byte[] accountId) {
        return new CommitResult(accountId, false);
    }

    public static CommitResult replayed(byte[] accountId) {
        return new CommitResult(accountId, true);
    }
}
