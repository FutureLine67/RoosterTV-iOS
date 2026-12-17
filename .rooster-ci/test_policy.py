import unittest
from policy import resolve_text
class ResolutionTests(unittest.TestCase):
    def test_distinct_code_edits(self):
        self.assertIsNone(resolve_text('Player.kt', b'x=1\n', b'x=2\n', b'x=3\n'))

    def test_branded_translations(self):
        a = b'<resources>\n<string name="app">Nuvio</string>\n</resources>\n'
        b = a.replace(b'Nuvio', b'Rooster TV')
        c = a.replace(b'</resources>', b'<string name="added">More</string>\n</resources>')
        self.assertEqual(resolve_text('res/values/strings.xml', a, b, c), c.replace(b'Nuvio', b'Rooster TV'))

    def test_versions(self):
        a = b'        versionCode = 1\n'
        b = a.replace(b'1', b'7')
        c = a.replace(b'1', b'2') + b'        newFeature = true\n'
        self.assertEqual(resolve_text('app/build.gradle.kts', a, b, c), b + b'        newFeature = true\n')

    def test_duplicate_translations(self):
        a = b'<resources>\n<string name="app">Nuvio</string>\n</resources>\n'
        self.assertIsNone(resolve_text('res/values/strings.xml', a, a, a.replace(b'</resources>', b'<string name="app">X</string></resources>')))

    def test_binary(self):
        self.assertIsNone(resolve_text('image.png', b'a\0', b'b\0', b'c\0'))

if __name__ == '__main__':
    unittest.main()
