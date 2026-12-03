"""生成机械设计制造及其自动化专业的模拟课表。

课程名取自真实培养方案的课程体系（通识/学科基础/专业核心/专业选修/实践），
重点覆盖机器人方向——因为这是提问学生的兴趣点。

只用 Python 生成 SQL，不直接连库：生成的文件可以先看、再执行。
"""
import random

random.seed(20261203)

TEACHERS = ["张伟", "李强", "王芳", "刘洋", "陈静", "杨帆", "赵磊", "周敏",
            "吴涛", "徐丽", "孙鹏", "马超", "朱琳", "胡军", "郭涛"]

# (课程名, 模块, 学分)
COURSES = [
    # 通识必修
    ("高等数学A(1)", "通识必修", 5.0), ("高等数学A(2)", "通识必修", 5.0),
    ("线性代数", "通识必修", 3.0), ("概率论与数理统计", "通识必修", 3.0),
    ("大学物理(1)", "通识必修", 4.0), ("大学物理(2)", "通识必修", 4.0),
    ("大学英语(1)", "通识必修", 3.0), ("大学英语(2)", "通识必修", 3.0),
    ("思想道德与法治", "通识必修", 3.0), ("马克思主义基本原理", "通识必修", 3.0),
    ("大学计算机基础", "通识必修", 2.0), ("体育(1)", "通识必修", 1.0), ("体育(2)", "通识必修", 1.0),
    # 学科基础
    ("工程制图", "学科基础", 4.0), ("理论力学", "学科基础", 4.0),
    ("材料力学", "学科基础", 4.0), ("机械原理", "学科基础", 4.0),
    ("机械设计", "学科基础", 4.0), ("电工电子技术", "学科基础", 4.0),
    ("工程材料", "学科基础", 3.0), ("互换性与技术测量", "学科基础", 3.0),
    ("流体力学", "学科基础", 3.0), ("热工基础", "学科基础", 3.0),
    ("控制工程基础", "学科基础", 3.0),
    # 专业核心
    ("机械制造技术基础", "专业核心", 4.0), ("数控技术", "专业核心", 3.0),
    ("液压与气压传动", "专业核心", 3.0), ("机械工程测试技术", "专业核心", 3.0),
    ("机电传动控制", "专业核心", 3.0), ("工业机器人技术", "专业核心", 4.0),
    ("CAD/CAM技术", "专业核心", 3.0), ("机械系统设计", "专业核心", 3.0),
    ("先进制造技术", "专业核心", 3.0), ("精密加工与特种加工", "专业核心", 3.0),
    # 专业选修（机器人方向）
    ("机器人学导论", "专业选修", 3.0), ("机器人运动学与动力学", "专业选修", 3.0),
    ("机器人控制系统设计", "专业选修", 3.0), ("机器视觉", "专业选修", 3.0),
    ("嵌入式系统原理", "专业选修", 3.0), ("PLC应用技术", "专业选修", 2.0),
    ("传感器与检测技术", "专业选修", 3.0), ("人工智能基础", "专业选修", 3.0),
    ("机器学习导论", "专业选修", 3.0), ("智能制造概论", "专业选修", 2.0),
    ("3D打印技术", "专业选修", 2.0), ("有限元分析", "专业选修", 3.0),
    ("ROS机器人操作系统", "专业选修", 2.0), ("多轴运动控制", "专业选修", 2.0),
    # 实践教学
    ("金工实习", "实践教学", 4.0), ("机械设计课程设计", "实践教学", 4.0),
    ("机械原理课程设计", "实践教学", 3.0), ("生产实习", "实践教学", 6.0),
    ("毕业设计", "实践教学", 12.0), ("机器人竞赛实训", "实践教学", 3.0),
    ("创新创业实践", "实践教学", 3.0), ("专业综合实验", "实践教学", 4.0),
]

ROOMS = ["机械楼A101", "机械楼A203", "机械楼A305", "机械楼B102", "工训中心201",
         "机房C401", "实验室D102", "多媒体教室教3-201"]
TERM = "2026-FALL"


def sql_escape(text):
    return text.replace("'", "''")


def main():
    lines = ["SET NAMES utf8mb4;", "DELETE FROM kb_meetings;", "DELETE FROM kb_sections;",
             "DELETE FROM kb_courses;", ""]
    section_id = 1
    meeting_id = 1
    course_id = 1

    for title, module, credits in COURSES:
        code = f"MECH{course_id:04d}"
        lines.append(
            f"INSERT INTO kb_courses (id, code, title, credits, module) VALUES "
            f"({course_id}, '{code}', '{sql_escape(title)}', {credits}, '{module}');")

        # 每门课 1-2 个教学班
        for label in ("01", "02")[: random.choice([1, 1, 2])]:
            capacity = random.choice([30, 40, 40, 50, 60, 80])
            selected = random.randint(0, int(capacity * 0.9))
            teacher = random.choice(TEACHERS)
            room = random.choice(ROOMS)
            lines.append(
                "INSERT INTO kb_sections (id, course_id, label, capacity, term_code, teacher, location, selected_count) "
                f"VALUES ({section_id}, {course_id}, '机械{label}', {capacity}, '{TERM}', "
                f"'{teacher}', '{room}', {selected});")

            # 1-2 个上课时段，避开 10 节以后
            slots = random.choice([1, 1, 2])
            used = set()
            for _ in range(slots):
                for _try in range(10):
                    day = random.randint(1, 5)
                    start = random.choice([1, 3, 5, 7, 9])
                    if (day, start) not in used:
                        used.add((day, start))
                        lines.append(
                            "INSERT INTO kb_meetings (id, section_id, day_of_week, start_period, end_period) "
                            f"VALUES ({meeting_id}, {section_id}, {day}, {start}, {start + 1});")
                        meeting_id += 1
                        break
            section_id += 1
        course_id += 1

    lines.append("")
    lines.append(f"SELECT '{course_id - 1} 门课 / {section_id - 1} 个班 / {meeting_id - 1} 个时段' AS summary;")
    with open("docs/seed-sections.sql", "w", encoding="utf-8") as f:
        f.write("\n".join(lines))
    print(f"生成 {course_id - 1} 门课 / {section_id - 1} 个班 / {meeting_id - 1} 个时段 -> docs/seed-sections.sql")


if __name__ == "__main__":
    main()
