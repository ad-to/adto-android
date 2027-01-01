# AdTo: what the provider asks Google's library for. The provider calls it by
# itself, so R8 would find it without these; they keep the names too, and
# tool/check_r8.sh finds them in a release build.
-keep class com.google.android.gms.ads.identifier.AdvertisingIdClient {
    public static *** getAdvertisingIdInfo(android.content.Context);
}
-keep class com.google.android.gms.ads.identifier.AdvertisingIdClient$Info {
    public java.lang.String getId();
    public boolean isLimitAdTrackingEnabled();
}
