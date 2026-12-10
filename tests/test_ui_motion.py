from PyQt6.QtCore import Qt
from PyQt6.QtTest import QTest
from PyQt6.QtWidgets import QApplication

from yanked_app import YankApp


app = QApplication([])
window = YankApp()
original_theme = window.current_theme
original_collapsed = window.settings.value("sidebar_collapsed", False, type=bool)
window.show()
app.processEvents()

assert window.nav_queue.isChecked()
assert window.form_card.isVisible()
window.show_section(1)
app.processEvents()
assert window.nav_history.isChecked()
assert not window.form_card.isVisible()
window.show_section(0)
app.processEvents()
assert window.nav_queue.isChecked()
assert window.form_card.isVisible()

target = window.start_button
position = target.pos()
QTest.mousePress(target, Qt.MouseButton.LeftButton, pos=target.rect().center())
QTest.qWait(25)
assert 0.96 < target.pressScale < 1.0, f"expected press feedback, got {target.pressScale}"
QTest.mouseRelease(target, Qt.MouseButton.LeftButton, pos=target.rect().center())
QTest.qWait(150)
assert abs(target.pressScale - 1.0) < 0.001
assert target.pos() == position, "pointer interactions must not move controls from their hitboxes"

window.set_sidebar_collapsed(True, persist=False, animate=False)
app.processEvents()
assert window.sidebar.width() == 72
assert window.nav_queue.width() == 44
window.set_sidebar_collapsed(False, persist=False, animate=False)
app.processEvents()
assert window.sidebar.width() == 218

window._sidebar_user_override = False
window.resize(800, window.height())
QTest.qWait(230)
assert window._sidebar_collapsed and window.sidebar.width() == 72
window.resize(960, window.height())
QTest.qWait(230)
assert not window._sidebar_collapsed and window.sidebar.width() == 218

window.settings.setValue("theme", original_theme)
window.settings.setValue("sidebar_collapsed", original_collapsed)
window.close()
app.quit()
print("PASS: desktop navigation, responsive sidebar sizing, and interruptible button feedback")
