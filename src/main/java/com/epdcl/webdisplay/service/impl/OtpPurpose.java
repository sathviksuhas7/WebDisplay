package com.epdcl.webdisplay.service.impl;

public enum OtpPurpose {
    PHONE_OLD,
    PHONE_NEW,
    EMAIL_OLD,
    EMAIL_NEW,
    PHONE_FOR_EMAIL,
    TRANSFER,
    /** A trusted person's code for approving someone else's payment (TrustCircle). */
    TRUSTED_APPROVAL,
    /** Second step of signing in. */
    LOGIN
}