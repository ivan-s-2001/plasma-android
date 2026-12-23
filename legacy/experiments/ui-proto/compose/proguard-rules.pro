# R8 (CONTRACT §4): модели фикстуры сериализуются kotlinx.serialization —
# сериализаторы и их поля не должны удаляться/переименовываться.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class app.plasmatv.proto.compose.**$$serializer { *; }
-keepclassmembers class app.plasmatv.proto.compose.** { *; }