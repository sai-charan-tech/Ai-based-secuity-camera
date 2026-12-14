import unittest
import example


class TestExample(unittest.TestCase):
    def test_boundary(self):
        window = example.AlertWindow()
        self.assertEqual(window.observe(0, known=False), "new alert")
        self.assertEqual(window.observe(14.99, known=False), "cooldown")
        self.assertEqual(window.observe(15, known=False), "new alert")

    def test_known_event(self):
        window = example.AlertWindow()
        self.assertEqual(window.observe(1, known=True), "known")
        self.assertIsNone(window.last_alert)

    def test_ordering(self):
        window = example.AlertWindow()
        window.observe(8, known=False)
        with self.assertRaises(ValueError):
            window.observe(7, known=False)

    def test_independent_sessions(self):
        a, b = example.AlertWindow(), example.AlertWindow()
        a.observe(1, known=False)
        self.assertEqual(b.observe(2, known=False), "new alert")


if __name__ == "__main__":
    unittest.main()
