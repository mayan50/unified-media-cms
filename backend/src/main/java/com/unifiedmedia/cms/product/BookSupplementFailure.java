package com.unifiedmedia.cms.product;

/** A failed or uncertain extension call, distinct from failed persistence or invalid ownership. */
public final class BookSupplementFailure extends IllegalStateException {
    public BookSupplementFailure(String message) { super(message); }
}
