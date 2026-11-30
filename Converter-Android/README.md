# 安卓端 · Converter

安卓应用使用 Kotlin 和 Android View。PDF 笔迹保存为标准 Ink 批注，作答后的文件可以传回 Mac 查看。

## 构建

准备 Android Studio、JDK 17 和 Android SDK Platform 36。工程最低支持 Android 12（API 31），首台实机验收设备为 Galaxy S24 Ultra。

用 Android Studio 打开本模块目录并同步 Gradle，或在本模块目录运行：

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

## 打开和作答

1. 手动把 Mac 导出的 PDF 传到手机。
2. 在三星「我的文件」里选中 PDF，选择用「Converter」打开。App 首页显示最近编辑的试卷。
3. 用 S Pen 写字，工具栏可选颜色、笔宽和橡皮擦。橡皮擦只擦掉划过的部分，写错或误擦可以撤销、重做。在「设置」中可以清空当前试卷的笔迹。
4. 用手指翻阅，双指缩放。放大时单指拖动当前页，缩回整页后可以翻页。S Pen 落笔时页面固定。
5. 在「设置」中分别选择横屏或竖屏，以及左右整页翻阅或上下连续滚动。App 按试卷记住这些设置和上次阅读位置。新试卷默认竖屏、上下连续滚动。

## 自动保存

写完一笔、擦除、撤销或重做后，应用自动保存，优先写回打开的 PDF。若无法写回，应用尝试在原目录中创建副本，例如 `试卷copy.pdf`。如果重名，依次尝试 `试卷copy1.pdf`、`试卷copy2.pdf`。如果应用无法在原目录创建文件，会让你选择一个可写目录。

副本保存成功后，后续笔迹保存到该副本。下次从「我的文件」再次打开原件时，可以选择继续副本中的作答或打开原卷。

## 验证

连接安卓设备后，在本模块目录运行：

```bash
./gradlew :app:connectedDebugAndroidTest
```

笔迹回归测试检查 PDF 写入、重新打开、局部擦除，以及保留已有的 PDF 批注。三星实机验收还需检查 S Pen 落笔时的触控表现，以及从「我的文件」打开后能否直接写回原件。

## 源码入口

- [MainActivity.kt](app/src/main/java/com/example/myapplication/MainActivity.kt) 处理打开文件、最近编辑列表、工具栏和保存流程。
- [PaperView.kt](app/src/main/java/com/example/myapplication/PaperView.kt) 处理翻阅、缩放、S Pen 输入和撤销重做。
- [ExamPdf.kt](app/src/main/java/com/example/myapplication/ExamPdf.kt) 渲染 PDF 页面、处理局部擦除并读写笔迹批注。
- [ExamFiles.kt](app/src/main/java/com/example/myapplication/ExamFiles.kt) 管理文件写回、副本命名和阅读设置。
