import QtQuick
import Quickshell
import Quickshell.Io

ShellRoot {
  id: root
  readonly property string seed: "한글 Loopy 🙂"
  function record() {
    witness.setText(JSON.stringify({source: source.text, receiver: receiver.text,
      selected: source.selectedText, sourceFocused: source.activeFocus,
      receiverFocused: receiver.activeFocus}) + "\n")
  }
  FileView {
    id: witness
    path: Quickshell.env("LOOPY_EDIT_WITNESS")
    watchChanges: false
    printErrors: false
  }
  FloatingWindow {
    id: window
    visible: true
    title: "Loopy owned editing fixture"
    implicitWidth: 520
    implicitHeight: 220
    color: "#20242c"
    TextInput {
      id: source
      x: 24; y: 32; width: 460; height: 48
      text: root.seed
      color: "white"
      font.pixelSize: 24
      focus: true
      onActiveFocusChanged: root.record()
      Keys.onPressed: function(event) {
        if (event.key === Qt.Key_Tab) {
          receiver.forceActiveFocus()
          event.accepted = true
          root.record()
        }
      }
    }
    TextInput {
      id: receiver
      x: 24; y: 112; width: 460; height: 48
      color: "white"
      font.pixelSize: 24
      onTextChanged: root.record()
      onActiveFocusChanged: root.record()
    }
  }
  Component.onCompleted: Qt.callLater(function() {
    source.forceActiveFocus()
    source.selectAll()
    root.record()
  })
}
