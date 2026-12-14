#!/system/bin/sh
# 测试：隐藏 /product/bin 下的 magisk 二进制文件名，重建 su 软链接保持 root 可用
echo "=== remount /product ==="
mount -o rw,remount /product 2>&1 || mount -o rw,remount / 2>&1
echo "=== 重命名 magisk 二进制 ==="
[ -f /product/bin/magisk ] && mv /product/bin/magisk /product/bin/.mg 2>&1
[ -f /product/bin/magiskpolicy ] && mv /product/bin/magiskpolicy /product/bin/.mgp 2>&1
echo "=== 重建软链接（保持 su/resetprop 可用）==="
rm -f /product/bin/su /product/bin/resetprop /product/bin/supolicy
ln -s .mg /product/bin/su
ln -s .mg /product/bin/resetprop
ln -s .mgp /product/bin/supolicy
echo "=== 验证 su 仍可用 ==="
su -c id
echo "=== 当前 product/bin ==="
ls -la /product/bin/ | grep -iE "mg|su|magisk|resetprop|supolicy"
