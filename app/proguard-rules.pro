# 应用专属混淆规则
# 推了么：保留行号；数据层不使用反射序列化，其余交给 R8 优化。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# BuildConfig 是 flavor 差异的唯一开关，保留即可（AGP 默认也会保留）。
-keep class com.androidlab.tuileme.BuildConfig { *; }
