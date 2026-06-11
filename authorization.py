# 生成authorization.csv脚本
import csv

# 文件名
csv_filename = "authorization.csv"
# 生成1~200的数据
data = [{"authorization": i} for i in range(1, 1001)]

# 写入CSV文件
with open(csv_filename, mode="w", newline="", encoding="utf-8") as f:
    writer = csv.DictWriter(f, fieldnames=["authorization"])
    writer.writeheader()
    writer.writerows(data)

print(f"✅ {csv_filename} 已生成，共1000条数据")