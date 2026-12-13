# Giữ các lớp của Google Mobile Ads & Google Sign-In/Auth
-keep class com.google.android.gms.ads.** { *; }
-keep interface com.google.android.gms.ads.** { *; }
-keep class com.google.android.gms.auth.** { *; }
-keep class com.google.android.gms.common.** { *; }

# Giữ metadata & annotation cần thiết
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Làm rối tên lớp/biến/hàm nâng cao hơn (tùy chọn)
-repackageclasses 'com.quanly.thuchi.o'
-allowaccessmodification
