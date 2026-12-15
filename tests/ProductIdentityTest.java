package com.firehome.manager;

/** Release metadata contract; safe to run on a plain JDK. */
public final class ProductIdentityTest {
    public static void main(String[] args) {
        check("Fire Home Bridge".equals(ProductIdentity.NAME), "public product name");
        check("com.firehome.manager".equals(ProductIdentity.ANDROID_APPLICATION_ID), "independent Android application ID");
        check("4.0.0".equals(ProductIdentity.VERSION), "human release version is canonical");
        check(ProductIdentity.VERSION.equals(ProductIdentity.VERSION_NAME), "Android versionName matches canonical release version");
        check(ProductIdentity.VERSION_CODE == 43, "versionCode advances from 3.2.7");
        check("FireHomeBridge".equals(ProductIdentity.LOG_TAG), "independent log tag");
        check("FireHomeBridge/4.0.0".equals(ProductIdentity.USER_AGENT), "user-agent matches public version");
        System.out.println("ProductIdentityTest: OK");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
