# CodePocket release R8 rules
-keepclassmembers enum com.google.zxing.BarcodeFormat {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.google.zxing.DecodeHintType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.google.zxing.EncodeHintType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
