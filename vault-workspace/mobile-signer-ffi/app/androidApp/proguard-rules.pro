# Looked up from native code (btleplug's JNI_OnLoad init, JNA's callbacks): renaming breaks them.
-keep class com.nonpolynomial.** { *; }
-keep class io.github.gedgygedgy.** { *; }
-keep class com.sun.jna.** { *; }
-keep class com.mebit.ffi.** { *; }

# JNA's desktop-only AWT helpers name classes Android does not have.
-dontwarn java.awt.**

# A release APK leaves out the debug build's fake Jade and Safe 7 and their public test phrase: R8 takes the gate as false, so nothing
# reaches com.mebit.app.data.FakeDevice and it is removed.
-assumevalues class com.mebit.app.data.FakeDeviceKt {
    boolean fakeDeviceAllowed() return false;
}
