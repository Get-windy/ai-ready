# -*- coding: utf-8 -*-
"""把工作区里的一个资源文件替换进已打好的 fat jar（避免整包重打）。

用法：
  python tools/patch-jar-resource.py <jar> <workdir-file> <jar-entry>

例：
  python tools/patch-jar-resource.py \
    backend/core/api/core-api/target/core-api-0.3.40-exec.jar \
    backend/core/api/core-api/src/main/resources/db/migration/V11.586.0__X.sql \
    BOOT-INF/classes/db/migration/V11.586.0__X.sql

注意：只用于 .sql / .xml / .yml 这类普通资源；**不要**用来替换 BOOT-INF/lib/*.jar
（嵌套 jar 必须以 ZIP_STORED 写入，见 tools/rebuild_run_jar.py）。
"""
import os
import sys
import zipfile


def main():
    """src 传 `-` 表示**删除** jar 里的该条目（用于撤回一个已被 jar 收录的迁移脚本）。"""
    jar, src, entry = sys.argv[1], sys.argv[2], sys.argv[3]
    assert os.path.exists(jar), jar
    deleting = (src == '-')
    data = None
    if not deleting:
        assert os.path.exists(src), src
        with open(src, 'rb') as f:
            data = f.read()

    tmp = jar + '.patchtmp'
    found = False
    with zipfile.ZipFile(jar, 'r') as zin, \
            zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED, allowZip64=True) as zout:
        for item in zin.infolist():
            if item.filename == entry:
                found = True
                if deleting:
                    continue
                zout.writestr(item, data)
                continue
            zout.writestr(item, zin.read(item.filename))
        if not found and not deleting:
            # 条目不存在则新增（用于补一个全新的资源文件，例如新迁移脚本）
            zout.writestr(entry, data)
    os.replace(tmp, jar)
    if deleting:
        print('[ok] %s %s in %s' % ('deleted' if found else 'absent(delete noop)', entry, jar))
    else:
        print('[ok] %s %s (%d bytes) in %s' % ('replaced' if found else 'added', entry, len(data), jar))


if __name__ == '__main__':
    main()
