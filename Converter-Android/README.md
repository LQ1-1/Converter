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
2. 在首页点「浏览 PDF 文件」，或在三星「我的文件」里选中 PDF，选择用「Converter」打开。也可以在首页「最近编辑」中点选文件继续作答。旧记录缺少文件位置时，重新选择对应 PDF 一次即可。
3. 用 S Pen 写字，点左上角「工具」或下拉手柄展开抽屉，上拉或点「收起」即可关闭。右上角显示当前使用的笔或橡皮，点按可切换，两处选择同步。切回笔时会保留原来的笔色。抽屉内可选颜色和笔宽。橡皮擦只擦掉划过的部分，写错或误擦可以撤销、重做。在「设置」中可以清空当前试卷的笔迹。
4. 用手指翻阅，双指缩放。放大时单指拖动当前页，缩回默认比例后可以翻页。S Pen 落笔时页面固定。
5. 在「设置」中分别选择横屏或竖屏，以及左右翻页或上下连续滚动。App 按试卷记住这些设置和上次阅读位置。横屏默认等比铺满宽度，页面较高时可上下拖动查看。新试卷默认竖屏、上下连续滚动。

## 外观与语言

在首页或阅读工具抽屉中点「设置」。中文和 English、白天和黑夜可以独立选择，应用会记住设置。黑夜模式会调整工具栏、设置弹窗和试卷周围的背景。阅读时和保存后的 PDF 与笔迹都保留原色。

## 手动保存

写完后展开工具抽屉，点「保存」。应用优先写回打开的 PDF，成功时静默完成。点左上角深红色「返回」或按系统返回键离开试卷时，只有在有未保存的笔迹时才会弹窗询问「保存并返回」还是「不保存返回」，没有未保存内容则直接返回；在首页按返回键退出应用时，若有未保存草稿才会弹出确认并可选择保存，否则直接退出。若无法写回，应用尝试在原目录中创建副本，例如 `试卷copy.pdf`。如果重名，依次尝试 `试卷copy1.pdf`、`试卷copy2.pdf`。如果应用无法在原目录创建文件，会让你选择一个可写目录。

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
