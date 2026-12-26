# 云栖小筑本地演示数据

在项目根目录使用 Python 3 和 Docker。脚本仅针对本地 Compose 容器 blog-ms-mysql-1，要求内置的站长账号和技术、生活、旅行三个分类已存在。先构建包含 public/covers 的门户镜像。图片来源见 [covers.md](covers.md)。

```powershell
python docker/db/demo/seed.py
python docker/db/demo/seed.py --apply "$env:TEMP/portal-import.json"
python docker/db/demo/seed.py --undo "$env:TEMP/portal-import.json"
```

无参数只查看计划和当前公开篇数。第二条导入，第三条按需撤回。每次导入指定一个新的本机回执路径，请保存第一次有效回执。脚本按站长和完整标题去重，已有同名文章不会被替换。六篇指定的自动化文章仅在 ID、作者、账号、完整标题及公开状态均匹配时转为 OFFLINE。导入期间请勿并发执行或编辑这些文章。

同一事务写入文章和搜索同步事件，已有发件箱服务会异步发送。回执只记录受影响的 ID、动作、版本、内容指纹。撤回时仅恢复本次转为 OFFLINE 且未改动的测试文，新文章按逻辑删除处理。后来编辑过的条目会跳过。标签、关联、互动、历史事件和自增序列会保留，撤回恢复的是公开内容。请仅使用自己生成的可信回执。
