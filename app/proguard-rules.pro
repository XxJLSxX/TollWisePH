# GraphHopper uses reflection and Jackson when loading graphs. Keep it whole.
-keep class com.graphhopper.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class org.locationtech.jts.** { *; }
-dontwarn **

# kotlinx.serialization models for tolls.json and the geocoder
-keep class ph.tollwise.core.toll.** { *; }
-keepclassmembers class ph.tollwise.** { *** Companion; }
